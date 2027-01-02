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

package grails.testing.gorm

import java.lang.annotation.ElementType
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.Validation
import jakarta.validation.ValidatorFactory
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import spock.lang.Specification

import org.springframework.beans.factory.annotation.Autowired

import grails.gorm.annotation.Entity
import grails.gorm.validation.ConstrainedEntity
import grails.gorm.validation.PersistentEntityValidator
import org.grails.datastore.gorm.validation.jakarta.JakartaPersistentEntityValidator

/**
 * The unit test datastore validates Bean Validation annotations together with the constraints block, like GORM does
 * at runtime.
 */
class BeanValidationSpec extends Specification implements DataTest {

    Class[] getDomainClassesToMock() {
        [BeanValidationRecord, BeanValidationParent, BeanValidationChild, BeanValidationGroupedRecord, BeanValidationShelf, BeanValidationShelfBook, BeanValidationInjectedRecord, BeanValidationRange, BeanValidationStock,
         BeanValidationPlainRecord]
    }

    Closure doWithSpring() {
        { ->
            beanValidationCodeService(BeanValidationCodeService)
            customFactory(Validation) { bean ->
                bean.factoryMethod = 'buildDefaultValidatorFactory'
                bean.destroyMethod = 'close'
            }
            factoryConsumer(FactoryConsumer) { bean -> bean.lazyInit = true }
        }
    }

    void 'a test can supply its own ValidatorFactory for injection by type'() {
        expect:
        applicationContext.getBean(FactoryConsumer).factory.is(applicationContext.getBean('customFactory'))
    }

    static class FactoryConsumer {
        @Autowired
        ValidatorFactory factory
    }

    void 'a custom annotation validator uses a bean from the test application context'() {
        given:
        final record = new BeanValidationInjectedRecord(code: 'OK')

        expect:
        record.validate()
        record.save(flush: true)

        when:
        record.code = 'invalid'

        then:
        !record.validate()
        record.errors.errorCount == 1
        record.errors.getFieldError('code').code == 'AcceptedTestCode'
        record.save() == null
    }

    void 'an instance that violated a class level constraint is valid once corrected'() {
        given:
        def range = new BeanValidationRange(low: 5, high: 1)

        expect:
        !range.validate()
        range.errors.errorCount == 1
        range.errors.globalErrors[0].code == 'OrderedRange'
        range.save() == null

        when: 'the range still violates the constraint and is validated again'
        range.validate()

        then: 'the violation is reported once'
        range.errors.errorCount == 1

        when: 'the range is corrected'
        range.high = 9

        then: 'the violation of the earlier validation is gone'
        range.validate()
        !range.hasErrors()
        range.save()
    }

    void 'a domain class with a bound annotation next to a range of another numeric type is mocked, validated and saved'() {
        given:
        def entity = datastore.mappingContext.getPersistentEntity(BeanValidationStock.name)
        def constraints = ((ConstrainedEntity) datastore.mappingContext.getEntityValidator(entity)).constrainedProperties
        def stock = new BeanValidationStock(quantity: 0L, capacity: 10L)

        expect: 'the annotations report what the range of the block admits'
        !stock.validate()
        stock.errors.errorCount == 2
        stock.errors.getFieldError('quantity').code == 'Min'
        stock.errors.getFieldError('capacity').code == 'Max'
        stock.save() == null

        when: 'the range of the block is violated'
        stock.quantity = 11L
        stock.capacity = 5L

        then:
        !stock.validate()
        stock.errors.errorCount == 1
        stock.errors.getFieldError('quantity').code == 'range.toobig'

        when:
        stock.quantity = 5L

        then:
        stock.validate()
        stock.save(flush: true)
        BeanValidationStock.count() == 1

        and: 'the constraints describe the tighter bounds, in the type of the property'
        constraints.quantity.min == 1L
        constraints.quantity.min instanceof Long
        constraints.quantity.max == 10L
        constraints.capacity.min == 0L
        constraints.capacity.max == 9L
        constraints.capacity.max instanceof Long
    }

    void 'the annotations and the constraints block are validated, each violation once'() {
        given:
        def record = new BeanValidationRecord(code: 'toolong')

        expect:
        !record.validate()
        record.errors.errorCount == 3
        record.errors.getFieldError('name').code == 'NotNull'
        record.errors.getFieldError('code').code == 'Size'
        record.errors.getFieldError('note').code == 'nullable'

        when:
        record = new BeanValidationRecord(name: 'name', code: 'code', note: 'note')

        then:
        record.save(flush: true)
        BeanValidationRecord.count() == 1
    }

    void 'a mocked domain class without Bean Validation annotations is validated by the GORM validator alone'() {
        given:
        def mappingContext = datastore.mappingContext

        expect: 'the validator a running application gives each class'
        mappingContext.getEntityValidator(mappingContext.getPersistentEntity(BeanValidationPlainRecord.name)).getClass() == PersistentEntityValidator
        mappingContext.getEntityValidator(mappingContext.getPersistentEntity(BeanValidationRecord.name)) instanceof JakartaPersistentEntityValidator

        and: 'the plain domain class is validated with its constraints block'
        !new BeanValidationPlainRecord().validate()
        new BeanValidationPlainRecord(name: 'name').validate()
    }

    void 'the constraints of the mocked domain describe the annotations'() {
        given:
        def entity = datastore.mappingContext.getPersistentEntity(BeanValidationRecord.name)
        def validator = datastore.mappingContext.getEntityValidator(entity)

        expect:
        validator instanceof ConstrainedEntity
        def constraints = ((ConstrainedEntity) validator).constrainedProperties
        !constraints.name.nullable
        constraints.code.maxSize == 5
        !constraints.note.nullable
    }

    void 'validation cascades to an annotated association, checking its annotations and its constraints block once'() {
        given:
        def parent = new BeanValidationParent(name: 'parent')
        parent.addToChildren(new BeanValidationChild(label: '', code: null))

        expect:
        !parent.validate()
        parent.errors.errorCount == 2
        parent.errors.getFieldError('children[0].label').code == 'NotBlank'
        parent.errors.getFieldError('children[0].code').code == 'nullable'
        parent.save() == null

        and: 'deepValidate: false leaves the child out'
        parent.validate(deepValidate: false)
    }

    void 'an annotation of another group than the default one leaves the constraints block in force'() {
        given:
        def record = new BeanValidationGroupedRecord()
        def entity = datastore.mappingContext.getPersistentEntity(BeanValidationGroupedRecord.name)
        def constraints = ((ConstrainedEntity) datastore.mappingContext.getEntityValidator(entity)).constrainedProperties

        expect: 'validate() does not run the group, so the block reports the null'
        !record.validate()
        record.errors.errorCount == 1
        record.errors.getFieldError('author').code == 'nullable'
        record.save() == null

        and: 'the constraints say what is enforced'
        !constraints.author.nullable
    }

    void 'an association marked @Valid of a domain class without constraint annotations is validated in the group its @ConvertGroup converts to'() {
        given: 'a shelf whose book violates an annotation of each group'
        def shelf = new BeanValidationShelf(name: 'shelf', book: new BeanValidationShelfBook(title: '', isbn: null))

        expect: 'the book is validated in PublishChecks, not in its default group'
        !shelf.validate()
        shelf.errors.errorCount == 1
        shelf.errors.getFieldError('book.title').code == 'NotBlank'
        shelf.save() == null
    }
}

@Entity
class BeanValidationStock {

    @Min(1L)
    Long quantity

    @Max(9L)
    Long capacity

    static constraints = {
        quantity range: 0..10
        capacity range: 0..10
    }
}

@Entity
class BeanValidationInjectedRecord {

    @AcceptedTestCode
    String code
}

@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.FIELD])
@Constraint(validatedBy = [AcceptedTestCodeValidator])
@interface AcceptedTestCode {
    String message() default 'The code is not accepted'
    Class<?>[] groups() default []
    Class<? extends Payload>[] payload() default []
}

class AcceptedTestCodeValidator implements ConstraintValidator<AcceptedTestCode, String> {

    @Autowired(required = false)
    BeanValidationCodeService beanValidationCodeService

    @Override
    boolean isValid(String value, ConstraintValidatorContext context) {
        beanValidationCodeService?.accepts(value) ?: false
    }
}

class BeanValidationCodeService {

    boolean accepts(String value) {
        value == 'OK'
    }
}

@OrderedRange
@Entity
class BeanValidationRange {

    Integer low
    Integer high
}

@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.TYPE])
@Constraint(validatedBy = [OrderedRangeValidator])
@interface OrderedRange {
    String message() default 'The low bound must not exceed the high bound'
    Class<?>[] groups() default []
    Class<? extends Payload>[] payload() default []
}

class OrderedRangeValidator implements ConstraintValidator<OrderedRange, BeanValidationRange> {

    @Override
    boolean isValid(BeanValidationRange range, ConstraintValidatorContext context) {
        range.low == null || range.high == null || range.low <= range.high
    }
}
