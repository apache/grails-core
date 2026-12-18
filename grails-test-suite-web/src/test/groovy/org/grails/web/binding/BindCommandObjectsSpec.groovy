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

package org.grails.web.binding

import grails.artefact.Artefact
import grails.gorm.transactions.Transactional
import grails.persistence.Entity
import grails.testing.gorm.DomainUnitTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.validation.Validateable
import grails.web.databinding.DataBindingUtils
import grails.web.databinding.GrailsWebDataBinder
import spock.lang.Issue
import spock.lang.Specification

class BindCommandObjectsSpec extends Specification implements ControllerUnitTest<BindCommandController>, DomainUnitTest<MyAuthor>  {
    static final String NAME = 'My name is...'

    @Issue('https://github.com/apache/grails-data-mapping/issues/1145')
    void "Test bind command to domain with constraints"() {
        when:
        def model = controller.bindDomain()

        then:
        model.domain
        !model.domain.hasErrors()
        model.domain.name == '111'
    }


    @Issue('https://github.com/apache/grails-core/issues/11054')
    void "Test bind domain to command"() {
        when:
        controller.createDomain()
        def model = controller.bindDomainToCommand()

        then:
        model.domain
        model.domain.name == BindCommandObjectsSpec.NAME
        model.command.name == BindCommandObjectsSpec.NAME
        model.command.placeOfBirth
    }

    void 'quoted map key indexed conversion failure is retained during Validateable validate'() {
        given:
        def command = new QuotedMapKeyCommand()

        when:
        DataBindingUtils.bindObjectToInstance(command, ["amounts['a']": 'abc'], ['amounts'], [], null)
        boolean valid = command.validate()

        then:
        !valid
        command.amounts['a'] == 7
        command.errors.hasFieldErrors('amounts[a]')
    }

    void 'indexed conversion failure on a Validateable child invalidates Validateable parent while keeping child error'() {
        given:
        def parent = new ValidateableIndexedParentCommand(child: new ValidateableIndexedChildCommand())

        when:
        DataBindingUtils.bindObjectToInstance(parent, [child: ['counts[0]': 'abc']], ['child.counts'], [], null)
        boolean parentValid = parent.validate()
        boolean childValid = parent.child.validate()

        then:
        !parentValid
        parent.errors.hasFieldErrors('child.counts[0]')
        !childValid
        parent.child.errors.hasFieldErrors('counts[0]')
    }

    void 'map key containing literal quotes retains indexed binding error during Validateable validate'() {
        given:
        def command = new LiteralQuotedMapKeyCommand()

        when:
        DataBindingUtils.bindObjectToInstance(command, ["amounts[\"'a'\"]": 'abc'], ['amounts'], [], null)
        boolean valid = command.validate()

        then:
        !valid
        command.amounts["'a'"] == 7
        command.errors.fieldError?.field == "amounts['a']"
        command.errors.fieldError?.bindingFailure
    }

    void 'blank element in repeated boxed integer parameters binds null without truncating collection'() {
        given:
        def command = new ValidateableIndexedChildCommand()

        when:
        DataBindingUtils.bindObjectToInstance(command, [counts: input], ['counts'], [], null)

        then:
        !command.hasErrors()
        command.counts == [1, null, 3]

        where:
        input << [['1', '', '3'] as String[], ['1', '   ', '3']]
    }

    void 'cascading domain validation fails when child has an indexed conversion error'() {
        given:
        mockDomains(IndexedChildDomain, CascadingParentDomain)
        def parent = new CascadingParentDomain(child: new IndexedChildDomain())

        when:
        DataBindingUtils.bindObjectToInstance(parent, [child: ['counts[0]': 'abc']], ['child.counts'], [], null)
        boolean valid = parent.validate()

        then:
        !valid
        parent.child.counts.isEmpty()
        parent.errors.getFieldErrors('child.counts[0]').size() == 1
        parent.child.errors.hasFieldErrors('counts[0]')
    }

    void 'non-cascading domain validation copies indexed child binding error without throwing or duplicating'() {
        given:
        mockDomains(IndexedChildDomain, NonCascadingParentDomain)
        def parent = new NonCascadingParentDomain(child: new IndexedChildDomain())

        when:
        DataBindingUtils.bindObjectToInstance(parent, [child: ['counts[0]': 'abc']], ['child.counts'], [], null)
        boolean valid = parent.validate()

        then:
        !valid
        parent.child.counts.isEmpty()
        parent.errors.getFieldErrors('child.counts[0]').size() == 1
        parent.child.errors.hasFieldErrors('counts[0]')
    }

    void 'non-cascading domain validation copies indexed binding error from separately bound child without auto-growing'() {
        given:
        mockDomains(IndexedChildDomain, NonCascadingParentDomain)
        def child = new IndexedChildDomain()
        DataBindingUtils.bindObjectToInstance(child, ['counts[0]': 'abc'], ['counts'], [], null)
        def parent = new NonCascadingParentDomain(child: child)

        when:
        boolean valid = parent.validate()

        then:
        !valid
        child.counts.isEmpty()
        parent.errors.getFieldErrors('child.counts[0]').size() == 1
    }

    void 'non-cascading domain parent becomes valid again after separately bound child is corrected or replaced'() {
        given:
        mockDomains(IndexedChildDomain, NonCascadingParentDomain)
        def child = new IndexedChildDomain(integerAmount: 7)
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: 'abc'], ['integerAmount'], [], null)
        def parent = new NonCascadingParentDomain(child: child)

        when: 'first validation imports the child binding failure with parent-qualified and child fallback codes'
        boolean firstValid = parent.validate()
        def importedError = parent.errors.getFieldError('child.integerAmount')

        then:
        !firstValid
        importedError != null
        importedError.rejectedValue == 'abc'
        importedError.codes.contains("typeMismatch.${NonCascadingParentDomain.name}.child.integerAmount".toString())
        importedError.codes.contains("${IndexedChildDomain.name}.integerAmount.typeMismatch".toString())

        when: 'the child is rebound with a valid value and the parent is re-validated'
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: '42'], ['integerAmount'], [], null)
        boolean secondValid = parent.validate()

        then:
        secondValid
        !parent.hasErrors()
        child.integerAmount == 42

        when: 'the child fails again and is then replaced by a valid child'
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: 'bad'], ['integerAmount'], [], null)
        boolean thirdValid = parent.validate()
        parent.child = new IndexedChildDomain(integerAmount: 99)
        boolean fourthValid = parent.validate()

        then:
        !thirdValid
        fourthValid
        !parent.hasErrors()
    }

    void 'overflowing scalar on an indexed cascading domain child fails parent validation'() {
        given:
        mockDomains(OrderLineDomain, OrderDomain)
        def order = new OrderDomain(lines: [new OrderLineDomain(quantity: 1)])

        when:
        DataBindingUtils.bindObjectToInstance(order, ['lines[0]': [quantity: '3000000000']], ['lines.quantity'], [], null)
        boolean valid = order.validate()

        then:
        !valid
        order.lines[0].quantity == 1
        order.errors.getFieldErrors('lines[0].quantity').size() == 1
        order.lines[0].errors.hasFieldErrors('quantity')
    }

    void 'separately bound cascading domain child scalar binding failure fails parent validation and clears when fixed'() {
        given:
        mockDomains(OrderLineDomain, OrderDomain)
        def line = new OrderLineDomain(quantity: 1)
        DataBindingUtils.bindObjectToInstance(line, [quantity: '3000000000'], ['quantity'], [], null)
        def order = new OrderDomain(lines: [line])

        when:
        boolean firstValid = order.validate()

        then:
        !firstValid
        order.errors.getFieldErrors('lines[0].quantity').size() == 1

        when:
        DataBindingUtils.bindObjectToInstance(line, [quantity: '5'], ['quantity'], [], null)
        boolean secondValid = order.validate()

        then:
        secondValid
        !order.hasErrors()
    }

    void 'validating a selected collection property preserves its indexed binding failure and excludes unrelated fields'() {
        given:
        mockDomains(IndexedChildDomain)
        def child = new IndexedChildDomain()
        DataBindingUtils.bindObjectToInstance(
                child,
                ['counts[0]': 'abc', integerAmount: 'xyz'],
                ['counts', 'integerAmount'],
                [],
                null)

        when:
        boolean partialValid = child.validate(['counts'])

        then:
        !partialValid
        child.errors.hasFieldErrors('counts[0]')
        !child.errors.hasFieldErrors('integerAmount')

        when:
        boolean fullValid = child.validate()

        then:
        !fullValid
        child.errors.hasFieldErrors('counts[0]')
    }

    void 'multi-level non-cascading associations forward indexed and scalar binding failures without throwing or losing rejected values'() {
        given:
        mockDomains(IndexedChildDomain, NonCascadingParentDomain, GrandNonCascadingDomain)
        def child = new IndexedChildDomain(integerAmount: 7)
        DataBindingUtils.bindObjectToInstance(
                child,
                ['counts[0]': 'abc', integerAmount: 'bad'],
                ['counts', 'integerAmount'],
                [],
                null)
        def parent = new NonCascadingParentDomain(child: child)
        def grand = new GrandNonCascadingDomain(parent: parent)

        when:
        boolean parentValid = parent.validate()
        boolean grandValid = grand.validate()

        then:
        !parentValid
        !grandValid
        child.counts.isEmpty()
        grand.errors.getFieldError('parent.child.counts[0]')?.rejectedValue == 'abc'
        grand.errors.getFieldError('parent.child.integerAmount')?.rejectedValue == 'bad'
        grand.errors.getFieldError('parent.child.counts[0]')?.code == 'typeMismatch'

        when: 'the child is fixed and both parent and grand are re-validated'
        DataBindingUtils.bindObjectToInstance(
                child,
                ['counts[0]': '10', integerAmount: '42'],
                ['counts', 'integerAmount'],
                [],
                null)
        boolean parentValidAfter = parent.validate()
        boolean grandValidAfter = grand.validate()

        then:
        parentValidAfter
        grandValidAfter
        !parent.hasErrors()
        !grand.hasErrors()
    }

    void 'cascading validation succeeds on embedded objects with an ordinary non-Errors errors property'() {
        given:
        mockDomains(ReportDomain)
        def report = new ReportDomain(summary: new ReportSummary(errors: 2, name: 'summary'))

        when:
        boolean valid = report.validate()

        then:
        valid
        !report.hasErrors()
        report.summary.errors == 2
    }

    void 'resolving imported error codes does not auto-grow through a cached nested BeanWrapper'() {
        given:
        mockDomains(IndexedChildDomain, CachedAccessorNonCascadingParentDomain)
        def child = new IndexedChildDomain(integerAmount: 7)
        DataBindingUtils.bindObjectToInstance(child, ['dates[0]': 'abc'], ['dates'], [], null)
        def parent = new CachedAccessorNonCascadingParentDomain(child: child)

        when:
        boolean valid = parent.validate()

        then:
        !valid
        child.dates.isEmpty()
        parent.errors.hasFieldErrors('child.dates[0]')
    }

    void 'indexed Set update records conversion failure only against the resolved element position'() {
        given:
        mockDomains(SetOrderLineDomain, SetOrderDomain)
        def line1 = new SetOrderLineDomain(quantity: 1)
        line1.id = 1L
        def line2 = new SetOrderLineDomain(quantity: 2)
        line2.id = 2L
        def order = new SetOrderDomain(lines: new LinkedHashSet([line1, line2]))

        when:
        DataBindingUtils.bindObjectToInstance(
                order,
                ['lines[0]': [id: 2L, quantity: '3000000000']],
                ['lines.quantity'],
                [],
                null)
        boolean valid = order.validate()

        then:
        !valid
        order.errors.fieldErrors.size() == 1
        !order.errors.hasFieldErrors('lines[0].quantity')
        order.errors.hasFieldErrors('lines[1].quantity')
        order.errors.getFieldError('lines[1].quantity').rejectedValue == '3000000000'
    }

    void 'optional blank field on an indexed domain child does not invalidate parent when convertEmptyStringsToNull is false'() {
        given:
        mockDomains(OrderLineDomain, OrderDomain)
        GrailsWebDataBinder binder = (GrailsWebDataBinder) applicationContext.getBean(DataBindingUtils.DATA_BINDER_BEAN_NAME)
        boolean previousConvertEmpty = binder.convertEmptyStringsToNull
        binder.convertEmptyStringsToNull = false
        def order = new OrderDomain(lines: [new OrderLineDomain(quantity: 1)])

        when:
        DataBindingUtils.bindObjectToInstance(order, ['lines[0]': [currency: '']], ['lines.currency'], [], null)
        boolean valid = order.validate()

        then:
        valid
        !order.hasErrors()
        !order.lines[0].hasErrors()

        cleanup:
        binder.convertEmptyStringsToNull = previousConvertEmpty
    }

    void 'imported child binding error resolves child-specific message ahead of generic fallback and preserves error code'() {
        given:
        mockDomains(IndexedChildDomain, NonCascadingParentDomain)
        messageSource.addMessage("${IndexedChildDomain.name}.integerAmount.typeMismatch", Locale.ENGLISH, 'Enter an integer')
        messageSource.addMessage('typeMismatch', Locale.ENGLISH, 'Invalid value')
        def child = new IndexedChildDomain(integerAmount: 7)
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: 'abc'], ['integerAmount'], [], null)
        def parent = new NonCascadingParentDomain(child: child)

        when:
        boolean valid = parent.validate()
        def fieldError = parent.errors.getFieldError('child.integerAmount')

        then:
        !valid
        fieldError != null
        fieldError.code == 'typeMismatch'
        messageSource.getMessage(fieldError, Locale.ENGLISH) == 'Enter an integer'

        when: 'a parent-specific override is also defined'
        messageSource.addMessage("typeMismatch.${NonCascadingParentDomain.name}.child.integerAmount", Locale.ENGLISH, 'Parent integer required')

        then: 'the parent-specific override takes precedence'
        messageSource.getMessage(fieldError, Locale.ENGLISH) == 'Parent integer required'
    }
}

@Artefact('Controller')
class BindCommandController {
    def bindDomain(){
        def domain = new MyAuthor(hairColour: "black")
        def command = new AuthorFieldCommand(name: "111")
        bindData(domain, command, [exclude: ['placeOfBirth']])
        domain.validate()
        [domain:domain]
    }

    @Transactional
    def createDomain(){
        def city = new MyCity(name: 'BIG').save()
        def a = new MyAuthor(name: BindCommandObjectsSpec.NAME, placeOfBirth: city, hairColour: 'red' ).save(flush:true)

    }

    def bindDomainToCommand(){
        def domain = MyAuthor.findByName(BindCommandObjectsSpec.NAME)
        def command = new AuthorFieldCommand()
        bindData(command, domain)
        [command:command, domain:domain]
    }
}


@Entity
class MyAuthor {
    String name
    String hairColour
    MyCity placeOfBirth

    static constraints = {
        name nullable:true
        placeOfBirth nullable:true
    }
}
@Entity
class MyCity {
    String name
}

class QuotedMapKeyCommand implements Validateable {
    Map<String, Integer> amounts = [a: 7]

    static constraints = {
        amounts nullable: true
    }
}

class LiteralQuotedMapKeyCommand implements Validateable {
    Map<String, Integer> amounts = ["'a'": 7]

    static constraints = {
        amounts nullable: true
    }
}

@Entity
class IndexedChildDomain {
    List<Integer> counts = []
    List<Date> dates = []
    Integer integerAmount

    static constraints = {
        counts nullable: true
        dates nullable: true
        integerAmount nullable: true
    }
}

@Entity
class OrderLineDomain {
    Integer quantity
    Currency currency

    static belongsTo = [order: OrderDomain]

    static constraints = {
        quantity min: 1
        currency nullable: true
        order nullable: true
    }
}

@Entity
class OrderDomain {
    List<OrderLineDomain> lines = []

    static hasMany = [lines: OrderLineDomain]

    static constraints = {
        lines nullable: true
    }
}

@Entity
class SetOrderLineDomain {
    Integer quantity

    static belongsTo = [order: SetOrderDomain]

    static constraints = {
        quantity min: 1
        order nullable: true
    }
}

@Entity
class SetOrderDomain {
    Set<SetOrderLineDomain> lines = new LinkedHashSet<>()

    static hasMany = [lines: SetOrderLineDomain]

    static constraints = {
        lines nullable: true
    }
}

@Entity
class GrandNonCascadingDomain {
    NonCascadingParentDomain parent

    static mapping = {
        parent cascadeValidate: 'none'
    }

    static constraints = {
        parent nullable: true
    }
}

@Entity
class CachedAccessorNonCascadingParentDomain {
    IndexedChildDomain child

    static mapping = {
        child cascadeValidate: 'none'
    }

    static constraints = {
        child nullable: true, validator: { val, obj, errors ->
            errors.getFieldValue('child.integerAmount')
            true
        }
    }
}

class ReportSummary {
    Integer errors = 2
    String name = 'summary'
}

@Entity
class ReportDomain {
    ReportSummary summary

    static embedded = ['summary']

    static constraints = {
        summary nullable: true
    }
}

@Entity
class CascadingParentDomain {
    IndexedChildDomain child

    static constraints = {
        child nullable: true
    }
}

@Entity
class NonCascadingParentDomain {
    IndexedChildDomain child

    static mapping = {
        child cascadeValidate: 'none'
    }

    static constraints = {
        child nullable: true
    }
}

class ValidateableIndexedChildCommand implements Validateable {
    List<Integer> counts = []

    static constraints = {
        counts nullable: true
    }
}

class ValidateableIndexedParentCommand implements Validateable {
    ValidateableIndexedChildCommand child

    static constraints = {
        child nullable: true
    }
}


class AuthorFieldCommand implements Validateable{
    MyCity placeOfBirth
    String name
    static constraints = {
        placeOfBirth nullable:true
    }
}

