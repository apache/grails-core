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

import org.springframework.validation.Errors
import org.springframework.validation.Validator
import spock.lang.Specification

import grails.gorm.validation.PersistentEntityValidator
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.web.databinding.DataBindingUtils
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.mapping.model.PersistentEntity

/**
 * Pins that binding follows a change to what a class constrains made while the application runs: through its
 * metaclass, through a category, by assigning its {@code constraints} block, through the constraints map of an
 * instance, or by replacing the validator of a domain class.
 */
class BindableRuntimeChangesSpec extends Specification implements ControllerUnitTest<BindableMatrixController>, DataTest {

    private static final Map SOURCE = [name: 'v-name', secret: 'v-secret', note: 'v-note']
    private static final List ALL = ['name', 'secret', 'note']

    Class<?>[] getDomainClassesToMock() {
        [BcAuthor, BcBook] as Class<?>[]
    }

    void cleanup() {
        GroovySystem.metaClassRegistry.removeMetaClass(BcPlainPogo)
        GroovySystem.metaClassRegistry.removeMetaClass(BcClosurePogo)
        GroovySystem.metaClassRegistry.removeMetaClass(BcBasePogo)
        DataBindingUtils.clearBindingCaches()
    }

    void 'a getConstraintsMap added through the metaclass is honoured by the next bind, and removing it restores the class'() {
        when: 'the class constrains nothing'
        def first = bind(new BcPlainPogo())

        then:
        first.secret == 'v-secret'

        when: 'its metaclass gains constraints that leave secret out'
        BcPlainPogo.metaClass.static.getConstraintsMap = { ->
            [secret: BindableMatrixFixtures.constrained(BcPlainPogo, 'secret', String, false)]
        }
        def second = bind(new BcPlainPogo())

        then:
        second.secret == null
        second.name == 'v-name'

        when: 'the metaclass is removed'
        GroovySystem.metaClassRegistry.removeMetaClass(BcPlainPogo)
        def third = bind(new BcPlainPogo())

        then:
        third.secret == 'v-secret'
    }

    void 'a constraints property added through the metaclass of an instance-less class is honoured by the next bind'() {
        when:
        bind(new BcPlainPogo())
        BcPlainPogo.metaClass.getConstraints = { ->
            [name: BindableMatrixFixtures.constrained(BcPlainPogo, 'name', String, false)]
        }
        def bound = bind(new BcPlainPogo())

        then:
        bound.name == null
        bound.secret == 'v-secret'
    }

    void 'a constraints property added through the metaclass of a superclass is honoured by the next bind of a subclass'() {
        when: 'the subclass constrains nothing'
        def first = bind(new BcChildPogo())

        then:
        first.secret == 'v-secret'

        when: 'the metaclass of its superclass gains constraints that leave secret out'
        BcBasePogo.metaClass.getConstraints = { ->
            [secret: BindableMatrixFixtures.constrained(BcChildPogo, 'secret', String, false)]
        }
        def second = bind(new BcChildPogo())

        then:
        second.secret == null
        second.name == 'v-name'

        when: 'that metaclass is removed'
        GroovySystem.metaClassRegistry.removeMetaClass(BcBasePogo)
        def third = bind(new BcChildPogo())

        then:
        third.secret == 'v-secret'
    }

    void 'a category that supplies getConstraintsMap is honoured while it is in use'() {
        when:
        def outside = bind(new BcPlainPogo())
        def inside = use(BindableConstraintsCategory) {
            bind(new BcPlainPogo())
        }
        def after = bind(new BcPlainPogo())

        then:
        outside.secret == 'v-secret'
        inside.secret == null
        after.secret == 'v-secret'
    }

    void 'assigning the constraints block of a class is honoured by the next bind'() {
        given:
        Closure original = BcClosurePogo.constraints

        when:
        def before = bind(new BcClosurePogo())
        BcClosurePogo.constraints = {
            name bindable: false
            secret bindable: true
        }
        def after = bind(new BcClosurePogo())

        then:
        before.name == 'v-name'
        before.secret == null
        after.name == null
        after.secret == 'v-secret'

        cleanup:
        BcClosurePogo.constraints = original
    }

    void 'each instance answers with its own constraints map'() {
        given:
        def protectsSecret = new BcInstanceMapPogo()
        def protectsName = new BcInstanceMapPogo(constraints: [
                name: BindableMatrixFixtures.constrained(BcInstanceMapPogo, 'name', String, false)])

        when:
        bind(protectsSecret)
        bind(protectsName)
        def protectsSecretAgain = bind(new BcInstanceMapPogo())

        then:
        protectsSecret.secret == null
        protectsSecret.name == 'v-name'
        protectsName.secret == 'v-secret'
        protectsName.name == null
        protectsSecretAgain.secret == null
    }

    void 'the constraints map of a validateable class evaluated again after its cache is cleared binds the same'() {
        when:
        def first = bindCommand()
        BcCommand.clearConstraintsMapCache()
        def second = bindCommand()

        then:
        first.secret == null
        first.name == 'v-name'
        second.secret == null
        second.name == 'v-name'
    }

    void 'a domain class whose validator holds no constraints still leaves out what its constraints block does'() {
        given:
        PersistentEntity entity = grailsApplication.mappingContext.getPersistentEntity(BcAuthor.name)
        Validator original = grailsApplication.mappingContext.getEntityValidator(entity)
        grailsApplication.mappingContext.addEntityValidator(entity, new NoConstraintsValidator())

        when:
        def author = new BcAuthor()
        DataBindingUtils.bindObjectToInstance(author, [name: 'v-name', internalCode: 'v-code'], ['name', 'internalCode'], [], null)

        then:
        author.name == 'v-name'
        author.internalCode == null

        cleanup:
        grailsApplication.mappingContext.addEntityValidator(entity, original)
    }

    void 'a domain class whose validator is rebuilt leaves out what its constraints block does'() {
        given:
        PersistentEntity entity = grailsApplication.mappingContext.getPersistentEntity(BcAuthor.name)
        Validator original = grailsApplication.mappingContext.getEntityValidator(entity)
        def evaluator = new DefaultConstraintEvaluator(applicationContext, grailsApplication.mappingContext)
        grailsApplication.mappingContext.addEntityValidator(entity, new PersistentEntityValidator(entity, applicationContext, evaluator))

        when:
        def author = new BcAuthor()
        DataBindingUtils.bindObjectToInstance(author, [name: 'v-name', internalCode: 'v-code'], ['name', 'internalCode'], [], null)

        then:
        author.name == 'v-name'
        author.internalCode == null

        cleanup:
        grailsApplication.mappingContext.addEntityValidator(entity, original)
    }

    private static Object bind(Object target) {
        DataBindingUtils.bindObjectToInstance(target, new LinkedHashMap(SOURCE), new ArrayList(ALL), [], null)
        target
    }

    private static BcCommand bindCommand() {
        def command = new BcCommand()
        DataBindingUtils.bindObjectToInstance(command, new LinkedHashMap(SOURCE), new ArrayList(ALL), [], null)
        command
    }
}

class BindableConstraintsCategory {

    static Map getConstraintsMap(BcPlainPogo self) {
        [secret: BindableMatrixFixtures.constrained(BcPlainPogo, 'secret', String, false)]
    }
}

class NoConstraintsValidator implements Validator {

    @Override
    boolean supports(Class<?> clazz) {
        true
    }

    @Override
    void validate(Object target, Errors errors) {
    }
}
