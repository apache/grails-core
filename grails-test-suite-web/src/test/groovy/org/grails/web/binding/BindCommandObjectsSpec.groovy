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

    void 'cascading validation does not resurrect stale imported errors from an un-revalidated intermediate parent'() {
        given:
        mockDomains(IndexedChildDomain, NonCascadingParentDomain, CascadingGrandDomain)
        def child = new IndexedChildDomain(integerAmount: 7)
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: 'abc'], ['integerAmount'], [], null)
        def parent = new NonCascadingParentDomain(child: child)
        def grand = new CascadingGrandDomain(parent: parent)

        expect: 'initial validation fails on both parent and grand'
        !parent.validate()
        parent.errors.hasFieldErrors('child.integerAmount')
        !grand.validate()
        grand.errors.hasFieldErrors('parent.child.integerAmount')

        when: 'child is fixed and grand is validated without revalidating parent'
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: '42'], ['integerAmount'], [], null)
        boolean grandValidAfterFix = grand.validate()

        then: 'grand validation succeeds without stale imported parent error'
        grandValidAfterFix
        !grand.hasErrors()

        when: 'child fails again, parent caches imported error, and parent.child is replaced before grand validates'
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: 'bad'], ['integerAmount'], [], null)
        assert !parent.validate()
        parent.child = new IndexedChildDomain(integerAmount: 99)
        boolean grandValidAfterReplace = grand.validate()

        then: 'grand validation succeeds with the replacement child'
        grandValidAfterReplace
        !grand.hasErrors()
    }

    void 'newly inserted SortedSet element records conversion failure against its final sorted position only'() {
        given:
        mockDomains(RankedOrderLineDomain, SortedSetOrderDomain)
        def existingValid = new RankedOrderLineDomain(rank: 2, quantity: 5)
        def order = new SortedSetOrderDomain(lines: new TreeSet([existingValid]))

        when: 'a lower-ranked invalid element is inserted ahead of the existing element'
        DataBindingUtils.bindObjectToInstance(
                order,
                ['lines[0]': [rank: 1, quantity: '3000000000']],
                ['lines.rank', 'lines.quantity'],
                [],
                null)
        boolean valid = order.validate()

        then: 'only index 0 (the newly inserted rank-1 element) reports the failure'
        !valid
        order.lines.size() == 2
        order.lines[0].rank == 1
        order.lines[1].is(existingValid)
        order.errors.fieldErrors.size() == 1
        order.errors.hasFieldErrors('lines[0].quantity')
        !order.errors.hasFieldErrors('lines[1].quantity')
        order.errors.getFieldError('lines[0].quantity').rejectedValue == '3000000000'

        when: 'the invalid element is corrected and the order is revalidated'
        DataBindingUtils.bindObjectToInstance(order.lines[0], [quantity: '4'], ['quantity'], [], null)
        boolean validAfterFix = order.validate()

        then: 'validation passes with no residual errors'
        validAfterFix
        !order.hasErrors()
    }

    void 'multiple newly inserted SortedSet elements qualify errors against their final sorted positions'() {
        given:
        mockDomains(RankedOrderLineDomain, SortedSetOrderDomain)
        def existingMiddle = new RankedOrderLineDomain(rank: 2, quantity: 5)
        def order = new SortedSetOrderDomain(lines: new TreeSet([existingMiddle]))

        when: 'an invalid rank-3 element and a valid rank-1 element are bound together'
        DataBindingUtils.bindObjectToInstance(
                order,
                ['lines[0]': [rank: 3, quantity: 'bad'], 'lines[1]': [rank: 1, quantity: '7']],
                ['lines.rank', 'lines.quantity'],
                [],
                null)
        boolean valid = order.validate()

        then: 'only index 2 (rank 3) has a field error'
        !valid
        order.lines.collect { it.rank } == [1, 2, 3]
        order.errors.fieldErrors.size() == 1
        order.errors.hasFieldErrors('lines[2].quantity')
        !order.errors.hasFieldErrors('lines[0].quantity')
        !order.errors.hasFieldErrors('lines[1].quantity')
    }

    void 'non-indexed overflow on a Validateable child fails parent validation and clears once corrected'() {
        given:
        Locale previousLocale = Locale.default
        Locale.default = Locale.US
        def parent = new ValidateableDoubleParentCommand(child: new ValidateableDoubleChildCommand(amount: 7d))

        when: 'a Double overflow string is bound to the nested Validateable child'
        DataBindingUtils.bindObjectToInstance(parent, [child: [amount: '1E400']], ['child.amount'], [], null)
        boolean validAfterOverflow = parent.validate()

        then: 'parent and child both record the binding failure even though child.amount stayed 7d'
        !validAfterOverflow
        parent.child.amount == 7d
        parent.errors.hasFieldErrors('child.amount')
        parent.child.errors.hasFieldErrors('amount')

        when: 'the child is rebound with a valid value and parent is revalidated'
        DataBindingUtils.bindObjectToInstance(parent.child, [amount: '50'], ['amount'], [], null)
        boolean validAfterFix = parent.validate()

        then: 'parent validation succeeds and clears the propagated binding error'
        validAfterFix
        !parent.hasErrors()
        !parent.child.hasErrors()

        when: 'the child fails again and is replaced by a valid child'
        DataBindingUtils.bindObjectToInstance(parent, [child: [amount: '1E400']], ['child.amount'], [], null)
        assert !parent.validate()
        parent.child = new ValidateableDoubleChildCommand(amount: 25d)
        boolean validAfterReplace = parent.validate()

        then: 'parent validation succeeds after child replacement'
        validAfterReplace
        !parent.hasErrors()

        cleanup:
        Locale.default = previousLocale
    }

    void 'correcting an indexed domain child clears the propagated binding failure on its web-bound parent'() {
        given:
        mockDomains(OrderLineDomain, OrderDomain)
        def order = new OrderDomain(lines: [new OrderLineDomain(quantity: 1)])

        when: 'binding fails on an indexed domain child through the parent'
        DataBindingUtils.bindObjectToInstance(order, ['lines[0]': [quantity: 'abc']], ['lines.quantity'], [], null)
        boolean validBefore = order.validate()

        then: 'parent validation fails on lines[0].quantity'
        !validBefore
        order.errors.hasFieldErrors('lines[0].quantity')
        order.lines[0].errors.hasFieldErrors('quantity')

        when: 'the child is rebound with a valid value and parent is revalidated'
        DataBindingUtils.bindObjectToInstance(order.lines[0], [quantity: '5'], ['quantity'], [], null)
        boolean validAfter = order.validate()

        then: 'parent validation succeeds with no lingering binding error'
        validAfter
        !order.hasErrors()
        !order.lines[0].hasErrors()
    }

    void 'Map key containing closing bracket preserves nested binding failure across Validateable validation and refresh'() {
        given:
        def parent = new ValidateableMapParentCommand()

        when: 'binding a child under a Map key containing a closing bracket'
        DataBindingUtils.bindObjectToInstance(
                parent,
                ["items['a]b']": [amount: 'abc']],
                ['items.amount'],
                [],
                null)
        boolean validAfterInitialBind = parent.validate()

        then: 'the child stays under key a]b and parent validation fails'
        parent.items.containsKey('a]b')
        !validAfterInitialBind
        parent.errors.hasFieldErrors('items[a]b].amount')
        parent.items['a]b'].errors.hasFieldErrors('amount')

        when: 'the attached child is separately bound with a failure on a different field'
        DataBindingUtils.bindObjectToInstance(
                parent.items['a]b'],
                [count: 'xyz'],
                ['count'],
                [],
                null)
        boolean validAfterFieldChange = parent.validate()

        then: 'parent drops items[a]b].amount and fails on items[a]b].count'
        !validAfterFieldChange
        !parent.errors.hasFieldErrors('items[a]b].amount')
        parent.errors.hasFieldErrors('items[a]b].count')
        parent.errors.getFieldError('items[a]b].count').rejectedValue == 'xyz'

        when: 'the child is rebound with valid values'
        DataBindingUtils.bindObjectToInstance(
                parent.items['a]b'],
                [amount: '1', count: '2'],
                ['amount', 'count'],
                [],
                null)
        boolean validAfterFix = parent.validate()

        then: 'parent validation succeeds'
        validAfterFix
        !parent.hasErrors()
    }

    void 'changing the failing field on an attached Validateable child keeps Validateable parent invalid with updated field'() {
        given:
        def parent = new ValidateableTwoFieldParentCommand(child: new ValidateableTwoFieldChildCommand())

        when: 'parent is bound with an invalid child amount'
        DataBindingUtils.bindObjectToInstance(parent, [child: [amount: 'abc']], ['child.amount'], [], null)
        boolean validFirst = parent.validate()

        then: 'parent fails on child.amount'
        !validFirst
        parent.errors.hasFieldErrors('child.amount')
        parent.errors.getFieldError('child.amount').rejectedValue == 'abc'

        when: 'the attached child is bound separately with an invalid count'
        DataBindingUtils.bindObjectToInstance(parent.child, [count: 'def'], ['count'], [], null)
        boolean validSecond = parent.validate()

        then: 'parent remains invalid and qualifies the new failing field child.count'
        !validSecond
        !parent.errors.hasFieldErrors('child.amount')
        parent.errors.hasFieldErrors('child.count')
        parent.errors.getFieldError('child.count').rejectedValue == 'def'

        when: 'the attached child is bound separately with a different invalid count value'
        DataBindingUtils.bindObjectToInstance(parent.child, [count: 'ghi'], ['count'], [], null)
        boolean validThird = parent.validate()

        then: 'parent reflects the updated rejected value'
        !validThird
        parent.errors.getFieldError('child.count').rejectedValue == 'ghi'

        when: 'the attached child is corrected'
        DataBindingUtils.bindObjectToInstance(parent.child, [amount: '10', count: '20'], ['amount', 'count'], [], null)
        boolean validFourth = parent.validate()

        then: 'parent validation passes'
        validFourth
        !parent.hasErrors()
    }

    void 'three-level Validateable parent refreshes when grandchild switches failing field without revalidating intermediate parent'() {
        given:
        def grand = new ValidateableGrandParentCommand(
                parent: new ValidateableTwoFieldParentCommand(child: new ValidateableTwoFieldChildCommand()))

        when: 'grand is bound with an invalid grandchild amount and validated'
        DataBindingUtils.bindObjectToInstance(
                grand,
                [parent: [child: [amount: 'abc']]],
                ['parent.child.amount'],
                [],
                null)
        boolean validBefore = grand.validate()

        then:
        !validBefore
        grand.errors.hasFieldErrors('parent.child.amount')

        when: 'grandchild is rebound with a failing count and grand validates without revalidating parent'
        DataBindingUtils.bindObjectToInstance(grand.parent.child, [count: 'xyz'], ['count'], [], null)
        boolean validAfterSwitch = grand.validate()

        then:
        !validAfterSwitch
        !grand.errors.hasFieldErrors('parent.child.amount')
        grand.errors.hasFieldErrors('parent.child.count')
        grand.errors.getFieldError('parent.child.count').rejectedValue == 'xyz'

        when: 'grandchild is fixed and grand validates again'
        DataBindingUtils.bindObjectToInstance(grand.parent.child, [amount: '1', count: '2'], ['amount', 'count'], [], null)
        boolean validAfterFix = grand.validate()

        then:
        validAfterFix
        !grand.hasErrors()
    }

    void 'multi-level non-cascading GORM parent refreshes when leaf child switches failing field without revalidating intermediate parent'() {
        given:
        mockDomains(IndexedChildDomain, NonCascadingParentDomain, GrandNonCascadingDomain)
        def child = new IndexedChildDomain(integerAmount: 7)
        DataBindingUtils.bindObjectToInstance(child, [integerAmount: 'abc'], ['integerAmount'], [], null)
        def parent = new NonCascadingParentDomain(child: child)
        def grand = new GrandNonCascadingDomain(parent: parent)

        expect:
        !parent.validate()
        parent.errors.hasFieldErrors('child.integerAmount')

        when: 'child switches to failing counts[0] and grand validates without revalidating parent'
        DataBindingUtils.bindObjectToInstance(child, ['counts[0]': 'xyz'], ['counts'], [], null)
        boolean grandValid = grand.validate()

        then:
        !grandValid
        !grand.errors.hasFieldErrors('parent.child.integerAmount')
        grand.errors.hasFieldErrors('parent.child.counts[0]')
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
class CascadingGrandDomain {
    NonCascadingParentDomain parent

    static constraints = {
        parent nullable: true
    }
}

@Entity
class RankedOrderLineDomain implements Comparable<RankedOrderLineDomain> {
    Integer rank
    Integer quantity

    static belongsTo = [order: SortedSetOrderDomain]

    static constraints = {
        rank nullable: false
        quantity min: 1
        order nullable: true
    }

    @Override
    int compareTo(RankedOrderLineDomain other) {
        int cmp = (this.rank ?: 0) <=> (other?.rank ?: 0)
        cmp != 0 ? cmp : System.identityHashCode(this) <=> System.identityHashCode(other)
    }
}

@Entity
class SortedSetOrderDomain {
    SortedSet<RankedOrderLineDomain> lines = new TreeSet<>()

    static hasMany = [lines: RankedOrderLineDomain]

    static constraints = {
        lines nullable: true
    }
}

class ValidateableDoubleChildCommand implements Validateable {
    Double amount

    static constraints = {
        amount nullable: false
    }
}

class ValidateableDoubleParentCommand implements Validateable {
    ValidateableDoubleChildCommand child

    static constraints = {
        child nullable: true, validator: { ValidateableDoubleChildCommand c ->
            c == null || c.amount == null || c.amount <= 100d
        }
    }
}

class ValidateableTwoFieldChildCommand implements Validateable {
    Integer amount
    Integer count

    static constraints = {
        amount nullable: true
        count nullable: true
    }
}

class ValidateableTwoFieldParentCommand implements Validateable {
    ValidateableTwoFieldChildCommand child

    static constraints = {
        child nullable: false
    }
}

class ValidateableGrandParentCommand implements Validateable {
    ValidateableTwoFieldParentCommand parent

    static constraints = {
        parent nullable: false
    }
}

class ValidateableMapParentCommand implements Validateable {
    Map<String, ValidateableTwoFieldChildCommand> items = [:]

    static constraints = {
        items nullable: true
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

