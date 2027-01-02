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
package org.grails.datastore.gorm.validation.jakarta

import java.lang.annotation.ElementType
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.GroupSequence
import jakarta.validation.Payload
import jakarta.validation.Valid
import jakarta.validation.Validation
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Null
import jakarta.validation.constraints.Size
import jakarta.validation.groups.ConvertGroup
import jakarta.validation.groups.Default

import org.hibernate.validator.group.GroupSequenceProvider
import org.hibernate.validator.spi.group.DefaultGroupSequenceProvider
import org.springframework.validation.DataBinder
import org.springframework.validation.Errors
import org.springframework.validation.SmartValidator
import org.springframework.validation.ValidationUtils
import org.springframework.validation.Validator as SpringValidator
import org.springframework.validation.annotation.Validated

import grails.gorm.annotation.Entity
import grails.gorm.validation.CascadingValidator
import grails.gorm.validation.ConstrainedEntity
import grails.gorm.validation.ConstrainedProperty
import grails.gorm.validation.PersistentEntityValidator
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.core.connections.ConnectionSourceSettings
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.validation.ValidationErrors
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Specification
import spock.lang.Unroll

class JakartaValidatorRegistrySpec extends Specification {

    MappingContext mappingContext = new KeyValueMappingContext("test")
    JakartaValidatorRegistry registry

    void setup() {
        mappingContext.addPersistentEntities(PlainBook, ValidatedBook, ConstrainedBook, MysteriousBook,
                AnnotatedShelf, AnnotatedShelfBook, PlainShelf, GroupedBook, PublishingShelf, PublishedBook, PublishedChapter,
                PublishedBookNote, SharedChapterBook, SharedChapter, SequencedBook, SequencedPart, CascadingShelf, ReviewedBook,
                ValidatedDocument, ValidatedReport, TitledBook, DetailedBook, ExtendedOwner, ExtendedChild, SequencedOwner, SequencedRoot,
                SequencedChild, SequencedGrandchild, AuditedRecord, AuditedRecordAuditor, ProvidedMember, LinkedAccount, LinkedRegion,
                LinkedOffice, FeaturedHolder, FeaturedItem, FeaturedAuthor, AnnotatedDocument, AnnotatedReport, AnnotatedFolder,
                UnannotatedDocument, AnnotatedMemo, UnannotatedFolder, SequencedRecord, TrackedBoard, TrackedTask, ProvidedRoster,
                ReinstatedMember, RangedStock, GuardedBook, GuardedItem, GuardedShelf, TraitedMember,
                TraitedGuest, TraitedClub, TraitedBadge, TraitedPatron, NormalizedItem, NormalizedCrest, NormalizedShelf,
                NormalizedRack, NormalizedSlot, TraitedParcel, DirectParcel, TraitedLetter, DirectLetter, TraitedStamp, TraitedCrate,
                AccessedGetterDefault, AccessedGetterTrim, AccessedTransientTrim, AccessedTransientDefault,
                AccessedTransientGetter, AccessedTransientMixed, AccessedTransientPlain, AccessedTransientOnly,
                ErroredBook, ErroredChapter, PlainErroredBook, PlainErroredChapter, DescribedAccount, PlainDescribedAccount,
                BoundedOther, PlainBoundedOther, BoundedGrouped, PlainBoundedGrouped, BoundedShort, PlainBoundedShort,
                BoundedFloat, PlainBoundedFloat)
        mappingContext.initialize()
        registry = new JakartaValidatorRegistry(mappingContext, new ConnectionSourceSettings())
        mappingContext.validatorRegistry = registry
    }

    void cleanup() {
        registry.close()
    }

    void "isAvailable reports that jakarta.validation is on the classpath"() {
        expect:
        JakartaValidatorRegistry.isAvailable()
    }

    void "returns a Jakarta backed entity validator for a constrained entity"() {
        given:
        def entity = mappingContext.getPersistentEntity(ValidatedBook.name)

        when:
        SpringValidator validator = registry.getValidator(entity)

        then: "it is the entity validator every consumer of the constraints looks for, backed by Bean Validation"
        validator instanceof JakartaPersistentEntityValidator
        validator instanceof PersistentEntityValidator
        ((JakartaPersistentEntityValidator) validator).beanValidator instanceof GormValidatorAdapter
    }

    void "falls back to the default constraint based validator for an unconstrained entity"() {
        given:
        def entity = mappingContext.getPersistentEntity(PlainBook.name)

        when:
        SpringValidator validator = registry.getValidator(entity)

        then:
        validator instanceof PersistentEntityValidator
        !(validator instanceof JakartaPersistentEntityValidator)
    }

    void "the validator of an annotated entity exposes the constraints block and the annotations as constraints"() {
        given:
        def entity = mappingContext.getPersistentEntity(ConstrainedBook.name)

        when:
        SpringValidator validator = registry.getValidator(entity)

        then:
        validator instanceof ConstrainedEntity
        Map<String, ConstrainedProperty> constraints = ((ConstrainedEntity) validator).constrainedProperties
        !constraints.title.nullable
        constraints.code.maxSize == 5
        constraints.code.nullable
        !constraints.isbn.nullable
        constraints.isbn.maxSize == 13

        and: "the same validator is returned every time"
        registry.getValidator(entity).is(validator)
    }

    void "the annotations and the constraints block are both validated, with a single error per violation"() {
        given:
        def entity = mappingContext.getPersistentEntity(ConstrainedBook.name)
        SpringValidator validator = registry.getValidator(entity)
        ConstrainedBook book = new ConstrainedBook(code: 'toolong')
        Errors errors = new ValidationErrors(book)

        when:
        validator.validate(book, errors)

        then:
        errors.getFieldErrorCount('title') == 1
        errors.getFieldError('title').code == 'NotNull'
        errors.getFieldErrorCount('code') == 1
        errors.getFieldError('code').code == 'Size'
        errors.getFieldErrorCount('isbn') == 1
        errors.getFieldError('isbn').code == 'nullable'
        errors.errorCount == 3

        when: "a null title is also required by the constraints block"
        book = new ConstrainedBook(code: 'ok', isbn: '1234567890123')
        errors = new ValidationErrors(book)
        validator.validate(book, errors)

        then: "Bean Validation reports it once"
        errors.errorCount == 1
        errors.getFieldError('title').code == 'NotNull'
    }

    @Unroll
    void "a stock with #property #value violates #codes, a bound annotation and a range or a min of the block both validated"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(RangedStock.name))
        RangedStock stock = new RangedStock(raised: 5L, lowered: 5L, whole: 5, typed: 5L, floored: 5L, counted: 5L, capped: 5L)
        stock[property] = value
        Errors errors = new ValidationErrors(stock)

        when:
        validator.validate(stock, errors)

        then:
        errors.errorCount == codes.size()
        errors.getFieldErrors(property)*.code as Set == codes as Set

        where:
        property  | value || codes
        'raised'  | 5L    || []
        'raised'  | 0L    || ['Min']
        'raised'  | 11L   || ['range.toobig']
        'raised'  | -1L   || ['range.toosmall', 'Min']
        'lowered' | 10L   || ['Max']
        'lowered' | -1L   || ['range.toosmall']
        'lowered' | 11L   || ['range.toobig', 'Max']
        'whole'   | 0     || ['Min']
        'whole'   | 11    || ['range.toobig']
        'typed'   | 0L    || ['Min']
        'typed'   | 11L   || ['range.toobig']
        'floored' | 0L    || ['Min']
        'floored' | -1L   || ['min.notmet', 'Min']
        'counted' | 1L    || ['min.notmet']
        'counted' | 11L   || ['range.toobig']
        'capped'  | 9L    || ['max.exceeded']
        'capped'  | -1L   || ['range.toosmall']
    }

    @Unroll
    void "the constraints of a stock describe #property between #min and #max, the tighter of its bound annotation and of the bounds of the block"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(RangedStock.name))

        when:
        ConstrainedProperty constrained = ((ConstrainedEntity) validator).constrainedProperties[property]

        then:
        constrained.min == min
        constrained.min.getClass() == min.getClass()
        constrained.max == max
        constrained.max?.getClass() == max?.getClass()
        (constrained.range != null) == ranged

        where:
        property  || min | max  | ranged
        'raised'  || 1L  | 10L  | true
        'lowered' || 0L  | 9L   | true
        'whole'   || 1   | 10   | true
        'typed'   || 1L  | 10L  | true
        'floored' || 1L  | null | false
        'counted' || 2L  | 10L  | true
        'capped'  || 0L  | 8L   | true
    }

    /**
     * A {@code validator} of the block is handed a null value unless {@code nullable: false} stops the validation
     * of the property first. Bean Validation reporting the null in its place, the null still stops the block:
     *
     * <pre>
     * property                                  | value | errors
     * &#64;NotNull title, nullable: false, validator  | null  | NotNull, the validator not called
     * &#64;NotNull title, nullable: false, validator  | 'ab'  | validator.invalid
     * &#64;NotBlank code, nullable: false, validator  | null  | NotBlank, the validator not called
     * &#64;NotBlank code, nullable: false, validator  | 'ab'  | validator.invalid
     * &#64;NotNull summary, nullable: true, validator | null  | NotNull and the error of the validator, called with null
     * &#64;NotNull label of a superclass, as title    | null  | NotNull, the validator not called
     * &#64;NotNull label of a superclass, as title    | 'ab'  | validator.invalid
     * </pre>
     */
    @Unroll
    void "a #type.simpleName with #property #value violates #codes, a null an annotation reports not reaching a validator of the block that nullable: false guards"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))
        Object guarded = type == GuardedBook ? new GuardedBook(title: 'title', code: 'code', summary: 'summary') : new GuardedItem(label: 'label')
        guarded[property] = value
        Errors errors = new ValidationErrors(guarded)

        when:
        validator.validate(guarded, errors)

        then:
        errors.errorCount == codes.size()
        errors.getFieldErrors(property)*.code as Set == codes as Set

        where:
        type        | property  | value   || codes
        GuardedBook | 'title'   | 'title' || []
        GuardedBook | 'title'   | null    || ['NotNull']
        GuardedBook | 'title'   | 'ab'    || ['validator.invalid']
        GuardedBook | 'code'    | null    || ['NotBlank']
        GuardedBook | 'code'    | 'ab'    || ['validator.invalid']
        GuardedBook | 'summary' | null    || ['NotNull', 'summary.missing']
        GuardedItem | 'label'   | null    || ['NotNull']
        GuardedItem | 'label'   | 'ab'    || ['validator.invalid']
    }

    void "a null an annotation reports does not reach a guarded validator of the block of an associated instance"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(GuardedShelf.name))
        GuardedShelf shelf = new GuardedShelf(name: 'shelf', books: [new GuardedBook(summary: 'summary')])
        Errors errors = new ValidationErrors(shelf)

        when:
        validator.validate(shelf, errors)

        then:
        errors.errorCount == 2
        errors.getFieldErrors('books[0].title')*.code == ['NotNull']
        errors.getFieldErrors('books[0].code')*.code == ['NotBlank']
    }

    /**
     * Whether a property is null is decided on the value the block is validated with, the one the entity holds,
     * which is also the one a field annotation is validated with. A getter giving another value changes neither:
     *
     * <pre>
     * property                                              | held  | getter gives | errors
     * &#64;NotNull name, nullable: false, blank: false          | '  '  | null         | blank
     * &#64;NotNull name                                         | ''    | null         | blank
     * &#64;NotNull name                                         | null  | null         | NotNull
     * &#64;NotNull code, nullable: false, validator             | ''    | null         | validator.invalid
     * &#64;NotNull label, nullable: false, validator            | null  | 'x'          | NotNull, the validator not called
     * &#64;NotNull label                                        | 'a'   | 'a'          | validator.invalid
     * &#64;NotBlank title, nullable: false, validator           | null  | 'x'          | NotBlank, the validator not called
     * &#64;NotNull motto of a trait, with the getter of the trait | '  '  | null         | blank
     * &#64;NotNull motto of a trait                             | null  | null         | NotNull
     * </pre>
     */
    @Unroll
    void "a #type.simpleName holding the #property #value behind a getter giving another value violates #codes"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))
        Object normalized = type == NormalizedItem ? new NormalizedItem(name: 'name', code: 'code', label: 'label', title: 'title') : new NormalizedCrest(motto: 'motto')
        normalized[property] = value
        Errors errors = new ValidationErrors(normalized)

        when:
        validator.validate(normalized, errors)

        then:
        errors.errorCount == codes.size()
        errors.getFieldErrors(property)*.code == codes

        where:
        type            | property | value  || codes
        NormalizedItem  | 'name'   | 'name' || []
        NormalizedItem  | 'name'   | '  '   || ['blank']
        NormalizedItem  | 'name'   | ''     || ['blank']
        NormalizedItem  | 'name'   | null   || ['NotNull']
        NormalizedItem  | 'code'   | ''     || ['validator.invalid']
        NormalizedItem  | 'code'   | 'ab'   || []
        NormalizedItem  | 'label'  | null   || ['NotNull']
        NormalizedItem  | 'label'  | 'a'    || ['validator.invalid']
        NormalizedItem  | 'title'  | null   || ['NotBlank']
        NormalizedCrest | 'motto'  | '  '   || ['blank']
        NormalizedCrest | 'motto'  | null   || ['NotNull']
        NormalizedCrest | 'motto'  | 'ok'   || []
    }

    void "the value an associated instance holds behind a getter decides what its block validates, until it is corrected"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(NormalizedShelf.name))
        NormalizedItem item = new NormalizedItem(name: '  ', code: 'code', label: null, title: 'title')
        NormalizedShelf shelf = new NormalizedShelf(name: 'shelf', items: [item])
        Errors errors = new ValidationErrors(shelf)

        when:
        validator.validate(shelf, errors)

        then:
        errors.errorCount == 2
        errors.getFieldErrors('items[0].name')*.code == ['blank']
        errors.getFieldErrors('items[0].label')*.code == ['NotNull']

        when:
        item.name = 'name'
        item.label = 'label'
        errors = new ValidationErrors(shelf)
        validator.validate(shelf, errors)

        then:
        !errors.hasErrors()
    }

    /**
     * A collection of associated objects is a persistent property the block reads from the entity as any other, so
     * the getter of the class does not decide whether it is null either:
     *
     * <pre>
     * &#64;NotNull slots, nullable: false, validator | held    | getter gives | errors
     *                                            | null    | an empty set | NotNull, the validator not called
     *                                            | 4 slots | the 4 slots  | validator.invalid
     *                                            | 1 slot  | the slot     | none
     * </pre>
     */
    @Unroll
    void "a rack holding #held slots behind a getter giving an empty set for none violates #codes"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(NormalizedRack.name))
        NormalizedRack rack = new NormalizedRack(name: 'rack')
        if (held != null) {
            rack.slots = (1..held).collect { int number -> new NormalizedSlot(label: 'slot' + number) } as Set
        }
        Errors errors = new ValidationErrors(rack)

        when:
        validator.validate(rack, errors)

        then:
        errors.errorCount == codes.size()
        errors.getFieldErrors('slots')*.code == codes

        where:
        held || codes
        null || ['NotNull']
        4    || ['validator.invalid']
        1    || []
    }

    /**
     * The provider reads the element an annotation is on, the field or the getter, while the block reads a
     * persistent property from the entity and any other property through its getter. Each validates the value it
     * reads, and a null the block reads is left to the annotation where the block declares {@code nullable: false}:
     *
     * <pre>
     * tag, nullable: false in the block                                    | held | errors
     * persistent, &#64;NotNull on a getter giving a default, validator         | null | none: the provider reads the default
     *                                                                      | 'a'  | validator.invalid
     * persistent, &#64;NotNull on a getter giving null for blank, blank: false | '  ' | blank and NotNull
     *                                                                      | null | NotNull
     * transient, &#64;NotNull on the field, getter giving null for blank       | '  ' | none: the provider reads the field
     *                                                                      | null | NotNull
     * transient, &#64;NotNull on the field, getter giving a default, validator | null | validator.invalid and NotNull
     *                                                                      | 'a'  | validator.invalid
     * transient, &#64;NotNull on a getter giving null for blank, blank: false  | '  ' | NotNull
     *                                                                      | null | NotNull
     * transient as the third, next to an annotated persistent property     | '  ' | none: the provider reads the field
     *                                                                      | null | NotNull
     * transient, &#64;NotNull on the field, validator                          | null | NotNull, the validator not called
     *                                                                      | 'a'  | validator.invalid
     * transient, &#64;NotNull on the field, no constraints block               | null | NotNull
     * </pre>
     */
    @Unroll
    void "a #type.simpleName holding the tag #value violates #codes"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))
        Object accessed = type.newInstance()
        if (type == AccessedTransientMixed) {
            accessed.title = 'title'
        }
        accessed.tag = value
        Errors errors = new ValidationErrors(accessed)

        when:
        validator.validate(accessed, errors)

        then:
        errors.errorCount == codes.size()
        errors.getFieldErrors('tag')*.code == codes

        and: "the tag is described as required"
        !((ConstrainedEntity) validator).constrainedProperties.tag.nullable

        where:
        type                     | value || codes
        AccessedGetterDefault    | null  || []
        AccessedGetterDefault    | 'a'   || ['validator.invalid']
        AccessedGetterDefault    | 'ab'  || []
        AccessedGetterTrim       | '  '  || ['blank', 'NotNull']
        AccessedGetterTrim       | null  || ['NotNull']
        AccessedGetterTrim       | 'ok'  || []
        AccessedTransientTrim    | '  '  || []
        AccessedTransientTrim    | null  || ['NotNull']
        AccessedTransientTrim    | 'ok'  || []
        AccessedTransientDefault | null  || ['validator.invalid', 'NotNull']
        AccessedTransientDefault | 'a'   || ['validator.invalid']
        AccessedTransientDefault | 'ab'  || []
        AccessedTransientGetter  | '  '  || ['NotNull']
        AccessedTransientGetter  | null  || ['NotNull']
        AccessedTransientGetter  | 'ok'  || []
        AccessedTransientMixed   | '  '  || []
        AccessedTransientMixed   | null  || ['NotNull']
        AccessedTransientMixed   | 'ok'  || []
        AccessedTransientPlain   | null  || ['NotNull']
        AccessedTransientPlain   | 'a'   || ['validator.invalid']
        AccessedTransientPlain   | 'ab'  || []
        AccessedTransientOnly    | null  || ['NotNull']
        AccessedTransientOnly    | 'ok'  || []
    }

    /**
     * An association with an error of its own is not cascaded to, whether its class is annotated or not, so the
     * annotations and the block of the associated object are validated once the association itself is valid:
     *
     * <pre>
     * book                          | number of its chapter | errors
     * &#64;Valid chapter, &#64;NotBlank title | 0, which its validator rejects | chapter: validator.invalid
     *                               | 1                     | chapter.title: NotBlank
     * without annotations           | 0, which its validator rejects | chapter: validator.invalid
     *                               | 1                     | chapter.title: nullable
     * </pre>
     */
    @Unroll
    void "a #type.simpleName whose chapter has the number #number violates #violations"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))
        Object book = type == ErroredBook
                ? new ErroredBook(title: 'title', chapter: new ErroredChapter(title: '', number: number))
                : new PlainErroredBook(title: 'title', chapter: new PlainErroredChapter(title: null, number: number))
        Errors errors = new ValidationErrors(book)

        when:
        validator.validate(book, errors)

        then:
        errors.fieldErrors.collectEntries { [(it.field): it.code] } == violations

        where:
        type             | number || violations
        ErroredBook      | 0      || [chapter: 'validator.invalid']
        ErroredBook      | 1      || ['chapter.title': 'NotBlank']
        PlainErroredBook | 0      || [chapter: 'validator.invalid']
        PlainErroredBook | 1      || ['chapter.title': 'nullable']
    }

    @Unroll
    void "the transient passwordConfirm of a #type.simpleName is described as required and of at least 8 characters, as a transient property the block constrains"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))

        when:
        ConstrainedProperty constrained = ((ConstrainedEntity) validator).constrainedProperties.passwordConfirm

        then: "a transient property is given no nullability by default, so it reads as required, annotated or not"
        !constrained.nullable
        constrained.minSize == 8

        where:
        type << [DescribedAccount, PlainDescribedAccount]
    }

    /**
     * A {@code min} or a {@code max} of the block next to a {@code range} whose endpoints are of another numeric type
     * cannot be read from a constrained property, whether its class is annotated or not: {@code getMin()} and
     * {@code getMax()} compare the bound with the endpoint of the range. The description of an annotated property
     * converts the endpoints where they can be converted, see the bounds of a stock above. What is left reads the
     * same on a class without annotations:
     *
     * <pre>
     * property                                              | block                        | reading
     * Long quantity, another property annotated             | min: 2L, range: 0..10        | min throws
     * Long quantity of a class without annotations          | min: 2L, range: 0..10        | min throws
     * Long amount, an annotation of another group only      | max: 8L, range: 0..10        | max throws
     * Long amount of a class without annotations            | max: 8L, range: 0..10        | max throws
     * &#64;NotNull Short small, which a range cannot hold       | min: (short) 2, range: 0..10 | min throws
     * Short small of a class without annotations            | min: (short) 2, range: 0..10 | min throws
     * &#64;NotNull Float factor, which a range cannot hold      | max: 8f, range: 0..10        | max throws
     * Float factor of a class without annotations           | max: 8f, range: 0..10        | max throws
     * </pre>
     */
    @Issue('https://github.com/apache/grails-core/issues/17792')
    @PendingFeature(reason = 'getMin() and getMax() of a constrained property compare a bound of the block with an endpoint of its range of another numeric type, for every domain class')
    @Unroll
    void "the #property of a #type.simpleName, bounded next to a range of another numeric type, reads between #min and #max"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))

        when:
        ConstrainedProperty constrained = ((ConstrainedEntity) validator).constrainedProperties[property]

        then:
        constrained.min == min
        constrained.max == max

        where:
        type                | property   || min | max
        BoundedOther        | 'quantity' || 2L  | 10L
        PlainBoundedOther   | 'quantity' || 2L  | 10L
        BoundedGrouped      | 'amount'   || 0L  | 8L
        PlainBoundedGrouped | 'amount'   || 0L  | 8L
        BoundedShort        | 'small'    || 2   | 10
        PlainBoundedShort   | 'small'    || 2   | 10
        BoundedFloat        | 'factor'   || 0f  | 8f
        PlainBoundedFloat   | 'factor'   || 0f  | 8f
    }

    @Unroll
    void "a #type.simpleName with the #property #value, bounded next to a range of another numeric type, violates #codes"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))
        Object bounded = type.newInstance(name: 'name')
        bounded[property] = value
        Errors errors = new ValidationErrors(bounded)

        when:
        validator.validate(bounded, errors)

        then:
        errors.errorCount == codes.size()
        errors.getFieldErrors(property)*.code == codes

        where:
        type                | property   | value      || codes
        BoundedOther        | 'quantity' | 1L         || ['min.notmet']
        BoundedOther        | 'quantity' | 5L         || []
        BoundedOther        | 'quantity' | 11L        || ['range.toobig']
        PlainBoundedOther   | 'quantity' | 1L         || ['min.notmet']
        PlainBoundedOther   | 'quantity' | 5L         || []
        PlainBoundedOther   | 'quantity' | 11L        || ['range.toobig']
        BoundedGrouped      | 'amount'   | 9L         || ['max.exceeded']
        BoundedGrouped      | 'amount'   | 5L         || []
        BoundedGrouped      | 'amount'   | -1L        || ['range.toosmall']
        PlainBoundedGrouped | 'amount'   | 9L         || ['max.exceeded']
        PlainBoundedGrouped | 'amount'   | 5L         || []
        PlainBoundedGrouped | 'amount'   | -1L        || ['range.toosmall']
        BoundedShort        | 'small'    | (short) 1  || ['min.notmet']
        BoundedShort        | 'small'    | (short) 5  || []
        BoundedShort        | 'small'    | (short) 11 || ['range.toobig']
        PlainBoundedShort   | 'small'    | (short) 1  || ['min.notmet']
        PlainBoundedShort   | 'small'    | (short) 5  || []
        PlainBoundedShort   | 'small'    | (short) 11 || ['range.toobig']
        BoundedFloat        | 'factor'   | 9f         || ['max.exceeded']
        BoundedFloat        | 'factor'   | 5f         || []
        BoundedFloat        | 'factor'   | -1f        || ['range.toosmall']
        PlainBoundedFloat   | 'factor'   | 9f         || ['max.exceeded']
        PlainBoundedFloat   | 'factor'   | 5f         || []
        PlainBoundedFloat   | 'factor'   | -1f        || ['range.toosmall']
    }

    /**
     * A property a class takes from a trait is held in a field named after the trait, which is the name the provider
     * gives it. It is validated, reported and described as the property the trait declares:
     *
     * <pre>
     * class                                           | alias     | errors
     * TraitedMember, alias nullable: false in the block | null      | alias: NotNull, once
     * TraitedMember                                   | 'toolong' | alias: Size
     * TraitedMember                                   | 'ok'      | none
     * TraitedGuest, no constraints block              | null      | alias: NotNull
     * TraitedGuest                                    | 'toolong' | alias: Size
     * TraitedPatron, alias of a trait its trait extends | null      | alias: NotNull, once
     * TraitedPatron                                   | 'toolong' | alias: Size
     * </pre>
     */
    @Unroll
    void "a #type.simpleName with the alias #alias of its trait violates #codes on alias"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))
        Object aliased = type.newInstance(name: 'name', alias: alias)
        Errors errors = new ValidationErrors(aliased)

        when:
        validator.validate(aliased, errors)

        then:
        errors.errorCount == codes.size()
        errors.fieldErrors*.field as Set == (codes ? ['alias'] : []) as Set
        errors.getFieldErrors('alias')*.code == codes
        errors.getFieldErrors('alias').every { it.rejectedValue == alias }

        where:
        type          | alias     || codes
        TraitedMember | null      || ['NotNull']
        TraitedMember | 'toolong' || ['Size']
        TraitedMember | 'ok'      || []
        TraitedGuest  | null      || ['NotNull']
        TraitedGuest  | 'toolong' || ['Size']
        TraitedGuest  | 'ok'      || []
        TraitedPatron | null      || ['NotNull']
        TraitedPatron | 'toolong' || ['Size']
        TraitedPatron | 'ok'      || []
    }

    @Unroll
    void "the constraints of a #type.simpleName describe the annotations of the alias of its trait under its name"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))

        when:
        Map<String, ConstrainedProperty> constraints = ((ConstrainedEntity) validator).constrainedProperties

        then:
        constraints.keySet().every { String name -> !name.contains('__') }
        !constraints.alias.nullable
        constraints.alias.maxSize == 5

        where:
        type << [TraitedMember, TraitedGuest, TraitedPatron]
    }

    void "an association marked @Valid that a class takes from a trait is validated once, by the GORM cascade"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(TraitedClub.name))
        TraitedClub club = new TraitedClub(name: 'club', badge: new TraitedBadge())
        Errors errors = new ValidationErrors(club)

        when:
        validator.validate(club, errors)

        then:
        errors.errorCount == 1
        errors.getFieldErrors('badge.label')*.code == ['NotBlank']
    }

    /**
     * An association marked {@code @Valid} that a class takes from a trait is validated in the groups of its owner,
     * converted as its {@code @ConvertGroup} declares, as the same association declared by the class is:
     *
     * <pre>
     * the stamp of                                    | hints     | validated in | errors
     * a parcel, converting Default to OnPublish       | none      | OnPublish    | stamp.label: NotBlank
     * a parcel                                        | OnPublish | OnPublish    | stamp.label: NotBlank
     * a letter, without a conversion                  | none      | Default      | stamp.code: NotNull
     * a letter                                        | OnPublish | OnPublish    | stamp.label: NotBlank
     * a crate, as a parcel, its getter annotated too  | none      | OnPublish    | stamp.label: NotBlank
     * a crate                                         | OnPublish | OnPublish    | stamp.label: NotBlank
     * </pre>
     *
     * The getter of the stamp of a crate is annotated by an interface, so the provider describes the property under
     * its name, without a cascade, next to the field of the trait.
     */
    @Unroll
    void "the stamp of a #type.simpleName validated with the hints #hints.simpleName violates #violations"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(type.name))
        Object owner = type.newInstance(name: 'name', stamp: new TraitedStamp())
        Errors errors = new ValidationErrors(owner)

        when:
        ValidationUtils.invokeValidator(validator, owner, errors, hints as Object[])

        then:
        errors.fieldErrors.collectEntries { [(it.field): it.code] } == violations

        where:
        type          | hints       || violations
        TraitedParcel | []          || ['stamp.label': 'NotBlank']
        DirectParcel  | []          || ['stamp.label': 'NotBlank']
        TraitedParcel | [OnPublish] || ['stamp.label': 'NotBlank']
        DirectParcel  | [OnPublish] || ['stamp.label': 'NotBlank']
        TraitedLetter | []          || ['stamp.code': 'NotNull']
        DirectLetter  | []          || ['stamp.code': 'NotNull']
        TraitedLetter | [OnPublish] || ['stamp.label': 'NotBlank']
        DirectLetter  | [OnPublish] || ['stamp.label': 'NotBlank']
        TraitedCrate  | []          || ['stamp.label': 'NotBlank']
        TraitedCrate  | [OnPublish] || ['stamp.label': 'NotBlank']
    }

    void "validation cascades to an annotated association, checking its annotations and its constraints block once"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(AnnotatedShelf.name))
        AnnotatedShelf shelf = new AnnotatedShelf(name: 'shelf')
        shelf.books = [new AnnotatedShelfBook(label: '', code: null, shelf: shelf)] as Set
        Errors errors = new ValidationErrors(shelf)

        when:
        validator.validate(shelf, errors)

        then: "the annotation and the constraints block of the book are each reported once, under the association"
        errors.errorCount == 2
        errors.getFieldError('books[0].label').code == 'NotBlank'
        errors.getFieldError('books[0].code').code == 'nullable'

        when: "validation does not cascade"
        errors = new ValidationErrors(shelf)
        ((CascadingValidator) validator).validate(shelf, errors, false)

        then: "the book is not checked"
        !errors.hasErrors()
    }

    void "a plain entity cascades to an annotated association"() {
        given:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(PlainShelf.name))
        PlainShelf shelf = new PlainShelf(name: 'shelf')
        shelf.books = [new ConstrainedBook(code: 'toolong', isbn: '1234567890123')] as Set
        Errors errors = new ValidationErrors(shelf)

        when:
        validator.validate(shelf, errors)

        then:
        validator instanceof PersistentEntityValidator
        !(validator instanceof JakartaPersistentEntityValidator)
        errors.errorCount == 2
        errors.getFieldError('books[0].title').code == 'NotNull'
        errors.getFieldError('books[0].code').code == 'Size'
    }

    void "an annotation of another group than the default one leaves the constraints block in force"() {
        given:
        def entity = mappingContext.getPersistentEntity(GroupedBook.name)
        SpringValidator validator = registry.getValidator(entity)
        GroupedBook book = new GroupedBook()
        Errors errors = new ValidationErrors(book)

        when:
        validator.validate(book, errors)

        then: "validate() does not run the group, so the block reports the null"
        errors.errorCount == 1
        errors.getFieldError('title').code == 'nullable'

        and: "the metadata says what is enforced"
        !((ConstrainedEntity) validator).constrainedProperties.title.nullable
    }

    void "an association marked @Valid is validated in the groups of its owner, converted as @ConvertGroup declares"() {
        given: "a book violating the annotations of both groups and its constraints block"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(PublishingShelf.name))
        PublishingShelf shelf = new PublishingShelf(name: 'shelf')
        PublishedBook book = new PublishedBook(shelf: shelf)
        book.chapter = new PublishedChapter(heading: '', book: book)
        book.note = new PublishedBookNote(summary: '', book: book)
        shelf.books = [book] as Set
        Errors errors = new ValidationErrors(shelf)

        when:
        validator.validate(shelf, errors)

        then: "the book is validated in OnPublish, so its block reports the null its default group annotation would"
        errors.getFieldError('books[0].label').code == 'NotBlank'
        errors.getFieldErrorCount('books[0].label') == 1
        errors.getFieldError('books[0].code').code == 'nullable'

        and: "its chapter, marked @Valid, in OnPublish too"
        errors.getFieldError('books[0].chapter.heading').code == 'NotBlank'
        !errors.hasFieldErrors('books[0].chapter.draft')

        and: "its note, not marked @Valid, in the default group, as on its own"
        errors.getFieldError('books[0].note.text').code == 'NotNull'
        !errors.hasFieldErrors('books[0].note.summary')
        errors.errorCount == 4

        when: "the book is validated on its own"
        errors = new ValidationErrors(book)
        registry.getValidator(mappingContext.getPersistentEntity(PublishedBook.name)).validate(book, errors)

        then: "it is validated in the default group, and so is its chapter"
        errors.getFieldError('label').code == 'nullable'
        errors.getFieldError('code').code == 'NotNull'
        errors.getFieldError('chapter.draft').code == 'NotNull'
        errors.getFieldError('note.text').code == 'NotNull'
        errors.errorCount == 4
    }

    void "the validator validates in the groups given as validation hints, cascading with them"() {
        given: "a book violating the annotations of both groups, with a chapter marked @Valid and a note"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(PublishedBook.name))
        PublishedBook book = new PublishedBook(label: '', code: null)
        book.chapter = new PublishedChapter(heading: '', book: book)
        book.note = new PublishedBookNote(summary: '', book: book)
        Errors errors = new ValidationErrors(book)

        when: "it is validated with the OnPublish group as a validation hint, as ValidationUtils and a DataBinder validate"
        ValidationUtils.invokeValidator(validator, book, errors, OnPublish)

        then: "the book is validated in OnPublish, so its block reports the null its default group annotation would"
        validator instanceof SmartValidator
        errors.getFieldError('label').code == 'NotBlank'
        errors.getFieldError('code').code == 'nullable'

        and: "its chapter, marked @Valid, in OnPublish too, and its note in the default group"
        errors.getFieldError('chapter.heading').code == 'NotBlank'
        !errors.hasFieldErrors('chapter.draft')
        errors.getFieldError('note.text').code == 'NotNull'
        !errors.hasFieldErrors('note.summary')
        errors.errorCount == 4

        when: "a DataBinder validates it with the group"
        DataBinder binder = new DataBinder(book)
        binder.validator = validator
        binder.validate(OnPublish)

        then:
        binder.bindingResult.getFieldError('label').code == 'NotBlank'
        binder.bindingResult.getFieldError('chapter.heading').code == 'NotBlank'
        binder.bindingResult.errorCount == 4

        when: "it is validated without hints"
        errors = new ValidationErrors(book)
        ValidationUtils.invokeValidator(validator, book, errors)

        then: "it is validated in the default group, where the block admits the empty label and the chapter is checked in"
        !errors.hasFieldErrors('label')
        errors.getFieldError('code').code == 'NotNull'
        errors.getFieldError('chapter.draft').code == 'NotNull'
        errors.getFieldError('note.text').code == 'NotNull'
        errors.errorCount == 3
    }

    void "an instance associated twice, each association converting the default group to another group, is validated in both"() {
        given: "a chapter valid for publishing but not for archiving, as the opening and the closing of a book"
        SharedChapter chapter = new SharedChapter(heading: 'Shared', archiveNote: '')
        SharedChapterBook book = new SharedChapterBook(title: 'Groups', opening: chapter, closing: chapter)
        Errors errors = new ValidationErrors(book)

        expect: "the provider reports the violation of the closing"
        beanValidationPaths(book) == ['closing.archiveNote']

        when:
        registry.getValidator(mappingContext.getPersistentEntity(SharedChapterBook.name)).validate(book, errors)

        then: "so does GORM, having validated the chapter in OnPublish as the opening and in OnArchive as the closing"
        errors.getFieldError('closing.archiveNote').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "a group sequence an association converts to is expanded before the conversions of the associated instance apply"() {
        given: "a part validated in a sequence of OnPublish, whose chapter converts OnPublish to OnArchive"
        SharedChapter chapter = new SharedChapter(heading: 'Shared', archiveNote: '')
        SequencedBook book = new SequencedBook(title: 'Sequence', part: new SequencedPart(heading: 'Part', chapter: chapter))
        Errors errors = new ValidationErrors(book)

        expect: "the provider validates the chapter in OnArchive"
        beanValidationPaths(book) == ['part.chapter.archiveNote']

        when:
        registry.getValidator(mappingContext.getPersistentEntity(SequencedBook.name)).validate(book, errors)

        then: "and so does GORM"
        errors.getFieldError('part.chapter.archiveNote').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "a group sequence none of whose groups is converted stops at the first group with a violation"() {
        given: "an epilogue violating both groups of the sequence it is validated in"
        SequencedBook book = new SequencedBook(title: 'Sequence', epilogue: new SharedChapter(heading: '', archiveNote: ''))
        Errors errors = new ValidationErrors(book)

        expect: "the provider stops after OnPublish"
        beanValidationPaths(book) == ['epilogue.heading']

        when:
        registry.getValidator(mappingContext.getPersistentEntity(SequencedBook.name)).validate(book, errors)

        then: "and so does GORM"
        errors.getFieldError('epilogue.heading').code == 'NotBlank'
        !errors.hasFieldErrors('epilogue.archiveNote')
        errors.errorCount == 1
    }

    void "an association marked @Valid of an entity without constraint annotations is validated in the group its @ConvertGroup converts to"() {
        given: "a shelf without an annotated property, whose book converts the default group to OnPublish"
        CascadingShelf shelf = new CascadingShelf(name: 'shelf', book: new ReviewedBook(title: '', isbn: null))
        Errors errors = new ValidationErrors(shelf)

        expect: "the provider validates the book in OnPublish"
        beanValidationPaths(shelf) == ['book.title']

        when:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(CascadingShelf.name))
        validator.validate(shelf, errors)

        then: "the shelf gets the validator honouring the conversion, so GORM does the same"
        validator instanceof JakartaPersistentEntityValidator
        errors.getFieldError('book.title').code == 'NotBlank'
        !errors.hasFieldErrors('book.isbn')
        errors.errorCount == 1
    }

    void "a subclass declaring no annotation of its own is validated with the annotations it inherits"() {
        given:
        ValidatedReport report = new ValidatedReport(title: '')
        Errors errors = new ValidationErrors(report)

        expect:
        beanValidationPaths(report) == ['title']

        when:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(ValidatedReport.name))
        validator.validate(report, errors)

        then:
        validator instanceof JakartaPersistentEntityValidator
        errors.getFieldError('title').code == 'NotBlank'
        errors.errorCount == 1
        !((ConstrainedEntity) validator).constrainedProperties.title.nullable
    }

    void "an entity whose only constraint is a class level one is validated with it"() {
        given:
        TitledBook book = new TitledBook(title: 'Same', subtitle: 'Same')
        Errors errors = new ValidationErrors(book)

        expect:
        beanValidationPaths(book) == ['']

        when:
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(TitledBook.name))
        validator.validate(book, errors)

        then:
        validator instanceof JakartaPersistentEntityValidator
        errors.errorCount == 1
        errors.globalErrors*.code == ['DistinctTitles']
    }

    void "a property marked @Valid that is not a persistent association is cascaded to by Bean Validation"() {
        given: "a book whose transient details violate an annotation"
        DetailedBook book = new DetailedBook(title: 'Details', details: new BookDetails(summary: ''))
        Errors errors = new ValidationErrors(book)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(DetailedBook.name))

        expect:
        beanValidationPaths(book) == ['details.summary']

        when:
        validator.validate(book, errors)

        then: "the details are validated under their path"
        errors.getFieldError('details.summary').code == 'NotBlank'
        errors.errorCount == 1

        when: "validation does not cascade to the associations"
        errors = new ValidationErrors(book)
        ((CascadingValidator) validator).validate(book, errors, false)

        then: "the details, which are no association, are validated all the same"
        errors.getFieldError('details.summary').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "a group of the owner no conversion converts is validated alone on the associated instance, without the converted groups it extends"() {
        given: "a child whose association converts Base, which the Extended group of its owner extends"
        ExtendedOwner owner = new ExtendedOwner(name: 'owner', child: new ExtendedChild(retired: 'yes', label: '', note: ''))
        Errors errors = new ValidationErrors(owner)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(ExtendedOwner.name))

        expect: "the provider validates the child in Extended alone and in Converted, not in Base"
        beanValidationPaths(owner, Extended) == ['child.label', 'child.note']

        when:
        ValidationUtils.invokeValidator(validator, owner, errors, Extended)

        then: "and so does GORM"
        errors.getFieldError('child.label').code == 'NotBlank'
        errors.getFieldError('child.note').code == 'NotBlank'
        !errors.hasFieldErrors('child.retired')
        errors.errorCount == 2

        when: "the owner is validated in Base"
        errors = new ValidationErrors(owner)
        ValidationUtils.invokeValidator(validator, owner, errors, Base)

        then: "the child is validated in Converted alone"
        beanValidationPaths(owner, Base) == ['child.label']
        errors.getFieldError('child.label').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "a group sequence an association converts to stops at the first group with a violation of the associated instance or of its own associations"() {
        given: "a child validated in StepA then StepB, whose grandchild converts StepA to StepX and violates it"
        SequencedOwner owner = new SequencedOwner(name: 'owner',
                child: new SequencedChild(a: 'ok', b: '', grandchild: new SequencedGrandchild(x: '')))
        Errors errors = new ValidationErrors(owner)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(SequencedOwner.name))

        expect: "the provider finds the violation of the grandchild in StepA and stops before StepB"
        beanValidationPaths(owner) == ['child.grandchild.x']

        when:
        validator.validate(owner, errors)

        then: "and so does GORM"
        errors.getFieldError('child.grandchild.x').code == 'NotBlank'
        !errors.hasFieldErrors('child.b')
        errors.errorCount == 1

        when: "the grandchild is valid"
        owner.child.grandchild.x = 'ok'
        errors = new ValidationErrors(owner)
        validator.validate(owner, errors)

        then: "the sequence goes on to StepB"
        beanValidationPaths(owner) == ['child.b']
        errors.getFieldError('child.b').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "a group sequence given as a validation hint stops at the first group with a violation anywhere in the graph"() {
        given: "a root violating StepA, whose child violates StepB"
        SequencedRoot root = new SequencedRoot(a: '', child: new SequencedChild(a: 'ok', b: '', grandchild: new SequencedGrandchild(x: 'ok')))
        Errors errors = new ValidationErrors(root)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(SequencedRoot.name))

        expect: "the provider stops after StepA"
        beanValidationPaths(root, StepAThenB) == ['a']

        when:
        ValidationUtils.invokeValidator(validator, root, errors, StepAThenB)

        then: "and so does GORM: the child is not validated in StepB"
        errors.getFieldError('a').code == 'NotBlank'
        !errors.hasFieldErrors('child.b')
        errors.errorCount == 1

        when: "the root is valid in StepA"
        root.a = 'ok'
        errors = new ValidationErrors(root)
        ValidationUtils.invokeValidator(validator, root, errors, StepAThenB)

        then:
        beanValidationPaths(root, StepAThenB) == ['child.b']
        errors.getFieldError('child.b').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "an initialized proxy of an annotated associated instance is validated as the instance it stands for"() {
        given: "a shelf whose book is an initialized proxy of a valid book"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(AnnotatedShelf.name))
        AnnotatedShelf shelf = new AnnotatedShelf(name: 'shelf')
        AnnotatedShelfBook book = new AnnotatedShelfBook(label: 'Label', code: 'C1', shelf: shelf)
        Session session = Mock(Session) {
            getMappingContext() >> mappingContext
            retrieve(_, _) >> book
        }
        AnnotatedShelfBook proxy = mappingContext.proxyFactory.createProxy(session, AnnotatedShelfBook, 1L)
        proxy.label
        shelf.books = [proxy] as Set
        Errors errors = new ValidationErrors(shelf)

        expect:
        mappingContext.proxyHandler.isProxy(proxy)
        mappingContext.proxyHandler.isInitialized(proxy)

        when:
        validator.validate(shelf, errors)

        then: "the annotations are checked on the book, whose fields the proxy does not carry"
        !errors.hasErrors()

        when: "the book violates an annotation"
        book.label = ''
        errors = new ValidationErrors(shelf)
        validator.validate(shelf, errors)

        then: "the violation is reported with the value of the book"
        errors.errorCount == 1
        errors.getFieldError('books[0].label').code == 'NotBlank'
        errors.getFieldError('books[0].label').rejectedValue == ''
    }

    void "a @ConvertGroup on a property marked @Valid that is not a persistent association converts the groups the owning instance is validated in"() {
        given: "a child validated in Extended without Base, whose transient details convert Extended to DetailsChecks and violate DetailsChecks and Base"
        ExtendedOwner owner = new ExtendedOwner(name: 'owner',
                child: new ExtendedChild(label: 'ok', note: 'ok', details: new ExtendedChildDetails(summary: '', draft: 'yes')))
        Errors errors = new ValidationErrors(owner)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(ExtendedOwner.name))

        expect: "the provider validates the details in DetailsChecks, through Extended, and not in Base, which the association converts"
        beanValidationPaths(owner, Extended) == ['child.details.summary']

        when:
        ValidationUtils.invokeValidator(validator, owner, errors, Extended)

        then: "and so does GORM"
        errors.getFieldError('child.details.summary').code == 'NotBlank'
        !errors.hasFieldErrors('child.details.draft')
        errors.errorCount == 1

        when: "the owner is validated in Base"
        errors = new ValidationErrors(owner)
        ValidationUtils.invokeValidator(validator, owner, errors, Base)

        then: "the child is validated in Converted alone, and so are its details"
        beanValidationPaths(owner, Base) == []
        !errors.hasErrors()
    }

    void "a transient property marked @Valid is cascaded to as the value it holds, whatever its declared type"() {
        given: "a child validated in Extended without Base, whose transient record, declared as an Object, converts Extended to DetailsChecks for its details"
        ExtendedOwner owner = new ExtendedOwner(name: 'owner', child: new ExtendedChild(label: 'ok', note: 'ok',
                record: new ExtendedChildRecord(details: new ExtendedChildDetails(summary: '', draft: 'yes'))))
        Errors errors = new ValidationErrors(owner)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(ExtendedOwner.name))

        expect: "the provider validates the details in DetailsChecks, as the class of the record converts Extended, and not in Base"
        beanValidationPaths(owner, Extended) == ['child.record.details.summary']

        when:
        ValidationUtils.invokeValidator(validator, owner, errors, Extended)

        then: "and so does GORM"
        errors.getFieldError('child.record.details.summary').code == 'NotBlank'
        !errors.hasFieldErrors('child.record.details.draft')
        errors.errorCount == 1
    }

    void "a custom constraint validating another domain instance leaves the validation it runs in unchanged"() {
        given: "a record whose transient details cascade to a leaf violating an annotation, and whose auditor a custom constraint validates on its own"
        AuditedRecord record = new AuditedRecord(name: 'audited', auditor: new AuditedRecordAuditor(login: 'auditor'),
                details: new AuditedRecordDetails(leaf: new AuditedRecordLeaf(label: '')))
        Errors errors = new ValidationErrors(record)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(AuditedRecord.name))
        ValidAuditorValidator.validator = registry.getValidator(mappingContext.getPersistentEntity(AuditedRecordAuditor.name))

        when:
        validator.validate(record, errors)

        then: "the leaf is validated although the constraint validated the auditor in between"
        errors.getFieldError('details.leaf.label').code == 'NotBlank'
        errors.errorCount == 1

        when: "the auditor is invalid"
        record.auditor.login = ''
        errors = new ValidationErrors(record)
        validator.validate(record, errors)

        then:
        errors.getFieldError('auditor').code == 'ValidAuditor'
        errors.getFieldError('details.leaf.label').code == 'NotBlank'
        errors.errorCount == 2

        cleanup:
        ValidAuditorValidator.validator = null
    }

    void "the nullability constraints of the block give way to the annotations of the sequence a group sequence provider chooses for the instance"() {
        given: "a member whose desk the block requires and a @Null of RetiredChecks forbids, a group its provider validates for a retired member"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(ProvidedMember.name))
        ProvidedMember member = new ProvidedMember(name: 'active', retired: false)
        Errors errors = new ValidationErrors(member)

        when: "an active member has no desk"
        validator.validate(member, errors)

        then: "the block requires one"
        errors.getFieldError('desk').code == 'nullable'
        errors.errorCount == 1

        when: "a retired member has no desk"
        member = new ProvidedMember(name: 'retired', retired: true)
        errors = new ValidationErrors(member)
        validator.validate(member, errors)

        then: "the @Null of the group the provider chose decides, as the provider does"
        beanValidationPaths(member) == []
        !errors.hasErrors()

        when: "a retired member has a desk"
        member.desk = 'A1'
        errors = new ValidationErrors(member)
        validator.validate(member, errors)

        then:
        errors.getFieldError('desk').code == 'Null'
        errors.errorCount == 1

        and: "the constraints describe the class as the provider does for no instance"
        !((ConstrainedEntity) validator).constrainedProperties.desk.nullable
    }

    void "a cycle of associations leads back to an instance validated with hints without validating it again"() {
        given: "an account validated in OnPublish, whose region, marked @Valid, has an office leading back to the account and to the region"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(LinkedAccount.name))
        LinkedAccount account = new LinkedAccount(summary: '', owner: null)
        LinkedRegion region = new LinkedRegion(code: '', name: null)
        region.office = new LinkedOffice(city: 'Oslo', account: account, region: region)
        account.region = region
        Errors errors = new ValidationErrors(account)

        expect: "the provider validates the account and its region in OnPublish, and cascades no further"
        beanValidationPaths(account, OnPublish) == ['region.code', 'summary']

        when:
        ValidationUtils.invokeValidator(validator, account, errors, OnPublish)

        then: "and so does GORM: the office leads back to the account and to the region, which are not validated again in the default group"
        errors.getFieldError('summary').code == 'NotBlank'
        errors.getFieldError('region.code').code == 'NotBlank'
        errors.errorCount == 2

        when: "the account is validated without hints"
        errors = new ValidationErrors(account)
        validator.validate(account, errors)

        then: "the default group annotations of the account and of the region are reported once each"
        errors.getFieldError('owner').code == 'NotNull'
        errors.getFieldError('region.name').code == 'NotNull'
        errors.errorCount == 2
    }

    void "the provider cascades through a persistent association marked @Valid of a bean it reached through a transient property"() {
        given: "a holder whose transient item, marked @Valid, has an author marked @Valid, both violating an annotation"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(FeaturedHolder.name))
        FeaturedHolder holder = new FeaturedHolder(name: 'holder', featured: new FeaturedItem(title: '', author: new FeaturedAuthor(name: '')))
        Errors errors = new ValidationErrors(holder)

        expect: "the provider cascades to the item, and from it to the author"
        beanValidationPaths(holder) == ['featured.author.name', 'featured.title']

        when:
        validator.validate(holder, errors)

        then: "and so does GORM, which does not reach the item itself"
        errors.getFieldError('featured.title').code == 'NotBlank'
        errors.getFieldError('featured.author.name').code == 'NotBlank'
        errors.errorCount == 2

        when: "the item is validated on its own"
        errors = new ValidationErrors(holder.featured)
        registry.getValidator(mappingContext.getPersistentEntity(FeaturedItem.name)).validate(holder.featured, errors)

        then: "GORM cascades to its author, which the provider leaves to it, so the author is validated once"
        errors.getFieldError('title').code == 'NotBlank'
        errors.getFieldError('author.name').code == 'NotBlank'
        errors.errorCount == 2
    }

    void "an instance of a subclass that is an entity of its own is validated by the validator of that entity"() {
        given: "a report, which extends documents with annotations and a constraints block of its own"
        SpringValidator documentValidator = registry.getValidator(mappingContext.getPersistentEntity(AnnotatedDocument.name))
        SpringValidator reportValidator = registry.getValidator(mappingContext.getPersistentEntity(AnnotatedReport.name))
        AnnotatedReport report = new AnnotatedReport(title: 'Report', pages: null, summary: '', code: null)
        Errors errors = new ValidationErrors(report)

        expect: "the validator of documents supports reports, and is not theirs"
        documentValidator.supports(AnnotatedReport)
        !reportValidator.is(documentValidator)

        when: "a report is handed to the validator of documents, as ValidationUtils does with a validator supporting its class"
        ValidationUtils.invokeValidator(documentValidator, report, errors)

        then: "the annotations and the block of reports are validated, as by their own validator"
        errors.getFieldError('pages').code == 'NotNull'
        errors.getFieldError('code').code == 'nullable'
        errors.errorCount == 2

        when: "with a group as a validation hint"
        errors = new ValidationErrors(report)
        ValidationUtils.invokeValidator(documentValidator, report, errors, OnPublish)

        then: "reports are validated in it"
        errors.getFieldError('summary').code == 'NotBlank'
        errors.getFieldError('code').code == 'nullable'
        errors.errorCount == 2

        when: "a document is handed to it"
        AnnotatedDocument document = new AnnotatedDocument(title: '')
        errors = new ValidationErrors(document)
        ValidationUtils.invokeValidator(documentValidator, document, errors)

        then: "it validates the document itself"
        errors.getFieldError('title').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "an associated instance of a subclass that is an entity of its own is validated with the annotations and the block of that entity"() {
        given: "a folder whose document, marked @Valid, is a report, which extends documents with annotations and a constraints block of its own"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(AnnotatedFolder.name))
        AnnotatedFolder folder = new AnnotatedFolder(name: 'folder',
                document: new AnnotatedReport(title: 'Report', pages: null, summary: '', code: null))
        Errors errors = new ValidationErrors(folder)

        expect: "the provider validates the document as the report it is"
        beanValidationPaths(folder) == ['document.pages']

        when:
        validator.validate(folder, errors)

        then: "and so does GORM, with the block of reports"
        errors.getFieldError('document.pages').code == 'NotNull'
        errors.getFieldError('document.code').code == 'nullable'
        errors.errorCount == 2

        when: "the folder is validated in OnPublish"
        errors = new ValidationErrors(folder)
        ValidationUtils.invokeValidator(validator, folder, errors, OnPublish)

        then: "the report is validated in it, as the association marked @Valid passes the group on"
        beanValidationPaths(folder, OnPublish) == ['document.summary']
        errors.getFieldError('document.summary').code == 'NotBlank'
        errors.getFieldError('document.code').code == 'nullable'
        errors.errorCount == 2

        when: "a folder without annotations holds a memo, an annotated subclass of documents without annotations"
        UnannotatedFolder plainFolder = new UnannotatedFolder(name: 'folder', document: new AnnotatedMemo(title: 'Memo', pages: null))
        errors = new ValidationErrors(plainFolder)
        registry.getValidator(mappingContext.getPersistentEntity(UnannotatedFolder.name)).validate(plainFolder, errors)

        then: "the memo is validated with its annotations, by the validator of memos"
        errors.getFieldError('document.pages').code == 'NotNull'
        errors.errorCount == 1

        when: "the folder holds a document"
        plainFolder.document = new UnannotatedDocument(title: 'Document')
        errors = new ValidationErrors(plainFolder)
        registry.getValidator(mappingContext.getPersistentEntity(UnannotatedFolder.name)).validate(plainFolder, errors)

        then:
        !errors.hasErrors()
    }

    void "an element of a transient set marked @Valid is cascaded to as the value it holds, whatever the declared type of the elements"() {
        given: "a child validated in Extended without Base, whose transient records, a set declared of Objects, convert Extended to DetailsChecks for their details"
        ExtendedOwner owner = new ExtendedOwner(name: 'owner', child: new ExtendedChild(label: 'ok', note: 'ok',
                records: [new ExtendedChildRecord(details: new ExtendedChildDetails(summary: '', draft: 'yes'))] as Set))
        Errors errors = new ValidationErrors(owner)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(ExtendedOwner.name))

        expect: "the provider validates the details in DetailsChecks, as the class of the record converts Extended, and not in Base, on a path without an index"
        beanValidationPaths(owner, Extended) == ['child.records[].details.summary']

        when:
        ValidationUtils.invokeValidator(validator, owner, errors, Extended)

        then: "and so does GORM"
        errors.getFieldError('child.records[].details.summary').code == 'NotBlank'
        !errors.hasFieldErrors('child.records[].details.draft')
        errors.errorCount == 1
    }

    void "a group given as a validation hint both on its own and in a group sequence is validated once"() {
        given: "a root violating StepA, whose child violates StepB, validated in StepA and in StepA then StepB"
        SequencedRoot root = new SequencedRoot(a: '', child: new SequencedChild(a: 'ok', b: '', grandchild: new SequencedGrandchild(x: 'ok')))
        Errors errors = new ValidationErrors(root)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(SequencedRoot.name))

        expect: "the provider reports the violation of StepA once, and the sequence, which StepA on its own does not stop, goes on to StepB"
        beanValidationPaths(root, StepA, StepAThenB) == ['a', 'child.b']

        when:
        ValidationUtils.invokeValidator(validator, root, errors, StepA, StepAThenB)

        then: "and so does GORM"
        errors.getFieldErrors('a')*.code == ['NotBlank']
        errors.getFieldError('child.b').code == 'NotBlank'
        errors.errorCount == 2

        when: "the sequence alone is given"
        errors = new ValidationErrors(root)
        ValidationUtils.invokeValidator(validator, root, errors, StepAThenB)

        then: "the violation of StepA stops it"
        beanValidationPaths(root, StepAThenB) == ['a']
        errors.getFieldError('a').code == 'NotBlank'
        errors.errorCount == 1
    }

    void "a violation of the constraints block stops a group sequence given as a validation hint after its first group"() {
        given: "a record without the code its block requires, valid in StepA and violating StepB"
        SequencedRecord record = new SequencedRecord(a: 'ok', b: '', code: null)
        Errors errors = new ValidationErrors(record)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(SequencedRecord.name))

        when:
        ValidationUtils.invokeValidator(validator, record, errors, StepAThenB)

        then: "the violation of the block counts as one of StepA, the first group the record is validated in, so StepB is not validated"
        errors.getFieldError('code').code == 'nullable'
        !errors.hasFieldErrors('b')
        errors.errorCount == 1

        when: "the record has a code"
        record.code = 'R1'
        errors = new ValidationErrors(record)
        ValidationUtils.invokeValidator(validator, record, errors, StepAThenB)

        then: "the sequence goes on to StepB"
        beanValidationPaths(record, StepAThenB) == ['b']
        errors.getFieldError('b').code == 'NotBlank'
        errors.errorCount == 1

        when: "StepA is given on its own as well"
        record.code = null
        errors = new ValidationErrors(record)
        ValidationUtils.invokeValidator(validator, record, errors, StepA, StepAThenB)

        then: "the violation of the block counts as one of the groups validated on their own, which stop no sequence"
        errors.getFieldError('code').code == 'nullable'
        errors.getFieldError('b').code == 'NotBlank'
        errors.errorCount == 2
    }

    void "an element of a basic collection marked @Valid is cascaded to by Bean Validation"() {
        given: "a task whose statuses, a basic collection of enums, hold one whose annotated getter fails"
        TrackedTask task = new TrackedTask(name: 'task', statuses: [TaskStatus.OPEN, TaskStatus.UNKNOWN] as Set)
        Errors errors = new ValidationErrors(task)
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(TrackedTask.name))

        expect: "the statuses are a persistent association without an associated entity, which GORM has no validator for"
        mappingContext.getPersistentEntity(TrackedTask.name).getPropertyByName('statuses') instanceof Basic
        beanValidationPaths(task) == ['statuses[].supported']

        when:
        validator.validate(task, errors)

        then: "the element is validated under its path"
        errors.getFieldError('statuses[].supported').code == 'AssertTrue'
        errors.errorCount == 1

        when: "validation does not cascade to the associations"
        errors = new ValidationErrors(task)
        ((CascadingValidator) validator).validate(task, errors, false)

        then: "the elements, which are no entities, are validated all the same"
        errors.getFieldError('statuses[].supported').code == 'AssertTrue'
        errors.errorCount == 1

        when: "the task is reached through an association of a board"
        TrackedBoard board = new TrackedBoard(name: 'board', tasks: [task] as List)
        errors = new ValidationErrors(board)
        registry.getValidator(mappingContext.getPersistentEntity(TrackedBoard.name)).validate(board, errors)

        then: "the element is validated under the path of the association"
        errors.getFieldError('tasks[0].statuses[].supported').code == 'AssertTrue'
        errors.errorCount == 1

        when: "every status is supported"
        task.statuses = [TaskStatus.OPEN, TaskStatus.DONE] as Set
        errors = new ValidationErrors(board)
        registry.getValidator(mappingContext.getPersistentEntity(TrackedBoard.name)).validate(board, errors)

        then:
        !errors.hasErrors()
    }

    void "the constraints of an associated instance are chosen after its beforeValidate callback"() {
        given: "a roster whose member, retired until its beforeValidate callback reinstates it, has no desk"
        SpringValidator validator = registry.getValidator(mappingContext.getPersistentEntity(ProvidedRoster.name))
        ProvidedRoster roster = new ProvidedRoster(name: 'roster', member: new ReinstatedMember(name: 'member', retired: true))
        Errors errors = new ValidationErrors(roster)

        when:
        validator.validate(roster, errors)

        then: "the member is validated as the active member the callback leaves, whose desk the block requires"
        !roster.member.retired
        errors.getFieldError('member.desk').code == 'nullable'
        errors.errorCount == 1

        when: "the roster is validated again"
        errors = new ValidationErrors(roster)
        validator.validate(roster, errors)

        then: "the result is the same"
        errors.getFieldError('member.desk').code == 'nullable'
        errors.errorCount == 1

        when: "the member has a desk"
        roster.member.retired = true
        roster.member.desk = 'A1'
        errors = new ValidationErrors(roster)
        validator.validate(roster, errors)

        then: "the @Null of the group of retired members, which the callback leaves the member out of, is not validated"
        !errors.hasErrors()
    }

    private static List<String> beanValidationPaths(Object instance, Class<?>... groups) {
        def factory = Validation.buildDefaultValidatorFactory()
        try {
            return factory.validator.validate(instance, groups)*.propertyPath*.toString().sort()
        }
        finally {
            factory.close()
        }
    }

    void "a custom constraint is still validated by Bean Validation"() {
        given:
        def entity = mappingContext.getPersistentEntity(MysteriousBook.name)
        SpringValidator validator = registry.getValidator(entity)
        MysteriousBook book = new MysteriousBook(secret: 'plain')
        Errors errors = new ValidationErrors(book)

        when:
        validator.validate(book, errors)

        then:
        errors.getFieldError('secret').code == 'Mysterious'
        ((ConstrainedEntity) validator).constrainedProperties.secret.appliedConstraints*.name == ['nullable']
    }

    void "exposes the underlying jakarta ValidatorFactory operations"() {
        expect:
        registry.validator != null
        registry.usingContext() != null
        registry.messageInterpolator != null
        registry.traversableResolver != null
        registry.constraintValidatorFactory != null
        registry.parameterNameProvider != null
        registry.clockProvider != null
        registry.unwrap(org.hibernate.validator.HibernateValidatorFactory) != null
    }

}

@Entity
class PlainBook {
    String title
}

@Entity
@Validated
class ValidatedBook {
    @NotBlank
    String title
}

@Entity
@Validated
class ConstrainedBook {
    @NotNull
    String title
    @Size(max = 5)
    String code
    String isbn

    static constraints = {
        title nullable: false
        isbn nullable: false, maxSize: 13
    }
}

/**
 * Bound annotations next to a {@code range} or a {@code min} of the block: a range of {@code Integer} endpoints on a
 * {@code Long} and on an {@code Integer} property, a range of {@code Long} endpoints and a {@code min}. And a
 * {@code min} and a {@code max} of the block next to such a range, on a property without a bound annotation.
 */
@Entity
class RangedStock {
    @Min(1L)
    Long raised
    @Max(9L)
    Long lowered
    @Min(1L)
    Integer whole
    @Min(1L)
    Long typed
    @Min(1L)
    Long floored
    @NotNull
    Long counted
    @NotNull
    Long capped

    static constraints = {
        raised range: 0..10
        lowered range: 0..10
        whole range: 0..10
        typed range: 0L..10L
        floored min: 0L
        counted min: 2L, range: 0..10
        capped max: 8L, range: 0..10
    }
}

/**
 * Validators of the block that do not expect null, guarded by {@code nullable: false}, and one that does.
 */
@Entity
class GuardedBook {
    @NotNull
    String title
    @NotBlank
    String code
    @NotNull
    String summary

    static constraints = {
        title nullable: false, validator: { String value -> value.size() > 2 }
        code nullable: false, validator: { String value -> value.trim().size() > 2 }
        summary nullable: true, validator: { String value -> value != null ?: 'summary.missing' }
    }
}

abstract class GuardedBase {
    @NotNull
    String label
}

@Entity
class GuardedItem extends GuardedBase {

    static constraints = {
        label nullable: false, validator: { String value -> value.size() > 2 }
    }
}

@Entity
class GuardedShelf {
    String name
    List<GuardedBook> books

    static hasMany = [books: GuardedBook]
}

trait Aliased {
    @NotNull
    @Size(max = 5)
    String alias
}

@Entity
class TraitedMember implements Aliased {
    String name

    static constraints = {
        alias nullable: false
    }
}

@Entity
class TraitedGuest implements Aliased {
    String name
}

trait Renamed extends Aliased {
}

@Entity
class TraitedPatron implements Renamed {
    String name

    static constraints = {
        alias nullable: false
    }
}

/**
 * Getters giving another value than the one the entity holds: a blank value read as null, and a null read as a
 * default.
 */
@Entity
class NormalizedItem {
    @NotNull
    String name
    @NotNull
    String code
    @NotNull
    String label
    @NotBlank
    String title

    static constraints = {
        name nullable: false, blank: false
        code nullable: false, validator: { String value -> value.length() > 1 }
        label nullable: false, validator: { String value -> value.length() > 1 }
        title nullable: false, validator: { String value -> value.length() > 1 }
    }

    String getName() {
        return name?.trim() ?: null
    }

    String getCode() {
        return code?.trim() ?: null
    }

    String getLabel() {
        return label ?: 'x'
    }

    String getTitle() {
        return title ?: 'x'
    }
}

trait Mottoed {
    @NotNull
    String motto

    String getMotto() {
        return motto?.trim() ?: null
    }
}

@Entity
class NormalizedCrest implements Mottoed {

    static constraints = {
        motto nullable: false, blank: false
    }
}

@Entity
class NormalizedShelf {
    String name
    List<NormalizedItem> items

    static hasMany = [items: NormalizedItem]
}

/**
 * A collection of associated objects behind a getter giving an empty set for none, with a validator of the block
 * that does not expect null.
 */
@Entity
class NormalizedRack {
    String name
    @NotNull
    Set<NormalizedSlot> slots

    static hasMany = [slots: NormalizedSlot]

    static constraints = {
        slots nullable: false, validator: { Set<NormalizedSlot> value -> value.size() <= 3 }
    }

    Set<NormalizedSlot> getSlots() {
        return slots ?: Collections.<NormalizedSlot> emptySet()
    }
}

@Entity
class NormalizedSlot {
    String label
}

/**
 * A persistent property annotated on its getter, which gives a default for null
 */
@Entity
class AccessedGetterDefault {
    String tag

    static constraints = {
        tag nullable: false, validator: { String value -> value.length() > 1 }
    }

    @NotNull
    String getTag() {
        return tag ?: 'x'
    }
}

/**
 * A persistent property annotated on its getter, which gives null for a blank value
 */
@Entity
class AccessedGetterTrim {
    String tag

    static constraints = {
        tag nullable: false, blank: false
    }

    @NotNull
    String getTag() {
        return tag?.trim() ?: null
    }
}

/**
 * A transient property annotated on its field, behind a getter giving null for a blank value
 */
@Entity
class AccessedTransientTrim {
    @NotNull
    String tag

    static transients = ['tag']

    static constraints = {
        tag nullable: false, blank: false
    }

    String getTag() {
        return tag?.trim() ?: null
    }
}

/**
 * A transient property annotated on its field, behind a getter giving a default for null
 */
@Entity
class AccessedTransientDefault {
    @NotNull
    String tag

    static transients = ['tag']

    static constraints = {
        tag nullable: false, validator: { String value -> value.length() > 1 }
    }

    String getTag() {
        return tag ?: 'x'
    }
}

/**
 * A transient property annotated on its getter, which gives null for a blank value
 */
@Entity
class AccessedTransientGetter {
    String tag

    static transients = ['tag']

    static constraints = {
        tag nullable: false, blank: false
    }

    @NotNull
    String getTag() {
        return tag?.trim() ?: null
    }
}

/**
 * As {@link AccessedTransientTrim}, next to an annotated persistent property
 */
@Entity
class AccessedTransientMixed {
    @NotNull
    String title
    @NotNull
    String tag

    static transients = ['tag']

    static constraints = {
        tag nullable: false, blank: false
    }

    String getTag() {
        return tag?.trim() ?: null
    }
}

/**
 * A transient property annotated on its field, with a validator of the block that does not expect null
 */
@Entity
class AccessedTransientPlain {
    @NotNull
    String tag

    static transients = ['tag']

    static constraints = {
        tag nullable: false, validator: { String value -> value.length() > 1 }
    }
}

/**
 * A transient property annotated on its field, without a constraints block
 */
@Entity
class AccessedTransientOnly {
    @NotNull
    String tag

    static transients = ['tag']
}

@Entity
class ErroredBook {
    String title
    @Valid
    ErroredChapter chapter

    static constraints = {
        chapter validator: { ErroredChapter value -> value == null || value.number > 0 }
    }
}

@Entity
class ErroredChapter {
    @NotBlank
    String title
    Integer number
}

@Entity
class PlainErroredBook {
    String title
    PlainErroredChapter chapter

    static constraints = {
        chapter validator: { PlainErroredChapter value -> value == null || value.number > 0 }
    }
}

@Entity
class PlainErroredChapter {
    String title
    Integer number

    static constraints = {
        title nullable: false
    }
}

@Entity
class DescribedAccount {
    String username
    @Size(min = 8)
    String passwordConfirm

    static transients = ['passwordConfirm']
}

@Entity
class PlainDescribedAccount {
    String username
    String passwordConfirm

    static transients = ['passwordConfirm']

    static constraints = {
        passwordConfirm minSize: 8
    }
}

/**
 * Bounds of the block next to a range of another numeric type, on a property the annotations of the class do not
 * describe, and on a class without annotations
 */
@Entity
class BoundedOther {
    @NotNull
    String name
    Long quantity

    static constraints = {
        quantity min: 2L, range: 0..10
    }
}

@Entity
class PlainBoundedOther {
    String name
    Long quantity

    static constraints = {
        quantity min: 2L, range: 0..10
    }
}

@Entity
class BoundedGrouped {
    @NotNull(groups = OnPublish)
    String name
    Long amount

    static constraints = {
        amount max: 8L, range: 0..10
    }
}

@Entity
class PlainBoundedGrouped {
    String name
    Long amount

    static constraints = {
        amount max: 8L, range: 0..10
    }
}

/**
 * Bounds of the block next to a range of a type a Groovy range cannot hold the endpoints of
 */
@Entity
class BoundedShort {
    String name
    @NotNull
    Short small

    static constraints = {
        small min: (short) 2, range: 0..10
    }
}

@Entity
class PlainBoundedShort {
    String name
    Short small

    static constraints = {
        small min: (short) 2, range: 0..10
    }
}

@Entity
class BoundedFloat {
    String name
    @NotNull
    Float factor

    static constraints = {
        factor max: 8f, range: 0..10
    }
}

@Entity
class PlainBoundedFloat {
    String name
    Float factor

    static constraints = {
        factor max: 8f, range: 0..10
    }
}

trait Badged {
    @Valid
    TraitedBadge badge
}

@Entity
class TraitedClub implements Badged {
    @NotNull
    String name
}

@Entity
class TraitedBadge {
    @NotBlank
    String label
}

trait Stamped {
    @Valid
    @ConvertGroup(from = Default, to = OnPublish)
    TraitedStamp stamp
}

trait Franked {
    @Valid
    TraitedStamp stamp
}

@Entity
class TraitedParcel implements Stamped {
    @NotNull
    String name
}

@Entity
class DirectParcel {
    @NotNull
    String name
    @Valid
    @ConvertGroup(from = Default, to = OnPublish)
    TraitedStamp stamp
}

@Entity
class TraitedLetter implements Franked {
    @NotNull
    String name
}

@Entity
class DirectLetter {
    @NotNull
    String name
    @Valid
    TraitedStamp stamp
}

interface StampRequired {
    @NotNull
    TraitedStamp getStamp()
}

/**
 * A crate whose stamp the provider describes twice: under its name, for the getter the interface annotates, and
 * under the name of the field the trait gives the class, which carries the cascade
 */
@Entity
class TraitedCrate implements Stamped, StampRequired {
    @NotNull
    String name
}

/**
 * A stamp with an annotation of the default group and one of another group, its block requiring neither property
 */
@Entity
class TraitedStamp {
    @NotBlank(groups = OnPublish)
    String label
    @NotNull
    String code

    static constraints = {
        label nullable: true
        code nullable: true
    }
}

@Entity
@Validated
class MysteriousBook {
    @Mysterious
    String secret
}

@Entity
@Validated
class AnnotatedShelf {
    @NotNull
    String name

    static hasMany = [books: AnnotatedShelfBook]
}

@Entity
@Validated
class AnnotatedShelfBook {
    @NotBlank
    String label
    String code

    static belongsTo = [shelf: AnnotatedShelf]

    static constraints = {
        code nullable: false
    }
}

@Entity
class PlainShelf {
    String name

    static hasMany = [books: ConstrainedBook]
}

interface OnPublish {}

@Entity
@Validated
class GroupedBook {
    @NotNull(groups = OnPublish)
    String title

    static constraints = {
        title nullable: false
    }
}

@Entity
@Validated
class PublishingShelf {
    @NotNull
    String name

    @Valid
    @ConvertGroup(from = Default, to = OnPublish)
    Set<PublishedBook> books

    static hasMany = [books: PublishedBook]
}

@Entity
@Validated
class PublishedBook {
    @NotBlank(groups = OnPublish)
    String label

    @NotNull
    String code

    @Valid
    PublishedChapter chapter

    PublishedBookNote note

    static belongsTo = [shelf: PublishingShelf]

    static constraints = {
        label nullable: false
        code nullable: false
    }
}

@Entity
@Validated
class PublishedChapter {
    @NotBlank(groups = OnPublish)
    String heading

    @NotNull
    String draft

    static belongsTo = [book: PublishedBook]
}

@Entity
@Validated
class PublishedBookNote {
    @NotBlank(groups = OnPublish)
    String summary

    @NotNull
    String text

    static belongsTo = [book: PublishedBook]
}

interface OnArchive {}

@GroupSequence([OnPublish])
interface PublishingSequence {}

@GroupSequence([OnPublish, OnArchive])
interface PublishingThenArchiving {}

@Entity
@Validated
class SharedChapterBook {
    @NotNull
    String title

    @Valid
    @ConvertGroup(from = Default, to = OnPublish)
    SharedChapter opening

    @Valid
    @ConvertGroup(from = Default, to = OnArchive)
    SharedChapter closing
}

@Entity
@Validated
class SharedChapter {
    @NotBlank(groups = OnPublish)
    String heading

    @NotBlank(groups = OnArchive)
    String archiveNote

    static belongsTo = [SharedChapterBook, SequencedBook, SequencedPart]
}

@Entity
@Validated
class SequencedBook {
    @NotNull
    String title

    @Valid
    @ConvertGroup(from = Default, to = PublishingSequence)
    SequencedPart part

    @Valid
    @ConvertGroup(from = Default, to = PublishingThenArchiving)
    SharedChapter epilogue
}

@Entity
@Validated
class SequencedPart {
    @NotNull
    String heading

    @Valid
    @ConvertGroup(from = OnPublish, to = OnArchive)
    SharedChapter chapter

    static belongsTo = [SequencedBook]
}

@Entity
class CascadingShelf {
    String name

    @Valid
    @ConvertGroup(from = Default, to = OnPublish)
    ReviewedBook book
}

@Entity
class ReviewedBook {
    @NotBlank(groups = OnPublish)
    String title

    @NotNull
    String isbn

    static belongsTo = [CascadingShelf]
}

@Entity
class ValidatedDocument {
    @NotBlank
    String title
}

@Entity
class ValidatedReport extends ValidatedDocument {
    String summary
}

@Constraint(validatedBy = [DistinctTitlesValidator])
@Target([ElementType.TYPE])
@Retention(RetentionPolicy.RUNTIME)
@interface DistinctTitles {

    String message() default 'the subtitle must differ from the title'

    Class<?>[] groups() default []

    Class<? extends Payload>[] payload() default []
}

class DistinctTitlesValidator implements ConstraintValidator<DistinctTitles, TitledBook> {

    @Override
    boolean isValid(TitledBook book, ConstraintValidatorContext context) {
        book == null || book.title == null || book.title != book.subtitle
    }
}

@Entity
@DistinctTitles
class TitledBook {
    String title
    String subtitle
}

@Entity
class DetailedBook {
    @NotNull
    String title

    @Valid
    BookDetails details

    static transients = ['details']
}

class BookDetails {
    @NotBlank
    String summary
}

interface Base {}

interface Extended extends Base {}

interface Converted {}

interface DetailsChecks {}

@Entity
class ExtendedOwner {
    @NotNull
    String name

    @Valid
    @ConvertGroup(from = Base, to = Converted)
    ExtendedChild child
}

@Entity
class ExtendedChild {
    @Null(groups = Base)
    String retired

    @NotBlank(groups = Converted)
    String label

    @NotBlank(groups = Extended)
    String note

    @Valid
    @ConvertGroup(from = Extended, to = DetailsChecks)
    ExtendedChildDetails details

    @Valid
    Object record

    @Valid
    Set<Object> records

    static belongsTo = [ExtendedOwner]

    static transients = ['details', 'record', 'records']
}

class ExtendedChildRecord {
    @Valid
    @ConvertGroup(from = Extended, to = DetailsChecks)
    ExtendedChildDetails details
}

class ExtendedChildDetails {
    @NotBlank(groups = DetailsChecks)
    String summary

    @Null(groups = Base)
    String draft
}

@Entity
class AuditedRecord {
    @NotNull
    String name

    @Valid
    AuditedRecordDetails details

    @ValidAuditor
    AuditedRecordAuditor auditor

    static transients = ['details', 'auditor']
}

class AuditedRecordDetails {
    @Valid
    AuditedRecordLeaf leaf
}

class AuditedRecordLeaf {
    @NotBlank
    String label
}

@Entity
class AuditedRecordAuditor {
    @NotBlank
    String login
}

@Constraint(validatedBy = [ValidAuditorValidator])
@Target([ElementType.FIELD])
@Retention(RetentionPolicy.RUNTIME)
@interface ValidAuditor {

    String message() default 'the auditor is not valid'

    Class<?>[] groups() default []

    Class<? extends Payload>[] payload() default []
}

/**
 * Validates the auditor with the validator of its entity, a validation of its own inside the one of the record.
 */
class ValidAuditorValidator implements ConstraintValidator<ValidAuditor, AuditedRecordAuditor> {

    static SpringValidator validator

    @Override
    boolean isValid(AuditedRecordAuditor auditor, ConstraintValidatorContext context) {
        if (auditor == null) {
            return true
        }
        Errors errors = new ValidationErrors(auditor)
        validator.validate(auditor, errors)
        return !errors.hasErrors()
    }
}

interface RetiredChecks {}

@Entity
@GroupSequenceProvider(ProvidedMemberSequenceProvider)
class ProvidedMember {
    @NotBlank
    String name

    boolean retired

    @Null(groups = RetiredChecks)
    String desk

    static constraints = {
        desk nullable: false
    }
}

class ProvidedMemberSequenceProvider implements DefaultGroupSequenceProvider<ProvidedMember> {

    @Override
    List<Class<?>> getValidationGroups(Class<?> klass, ProvidedMember member) {
        List<Class<?>> sequence = [ProvidedMember]
        if (member?.retired) {
            sequence.add(RetiredChecks)
        }
        return sequence
    }
}

interface StepA {}

interface StepB {}

interface StepX {}

@GroupSequence([StepA, StepB])
interface StepAThenB {}

@Entity
class SequencedOwner {
    @NotNull
    String name

    @Valid
    @ConvertGroup(from = Default, to = StepAThenB)
    SequencedChild child
}

@Entity
class SequencedRoot {
    @NotBlank(groups = StepA)
    String a

    @Valid
    SequencedChild child
}

@Entity
class SequencedChild {
    @NotBlank(groups = StepA)
    String a

    @NotBlank(groups = StepB)
    String b

    @Valid
    @ConvertGroup(from = StepA, to = StepX)
    SequencedGrandchild grandchild

    static belongsTo = [SequencedOwner, SequencedRoot]
}

@Entity
class SequencedGrandchild {
    @NotBlank(groups = StepX)
    String x

    static belongsTo = [SequencedChild]
}

@Entity
class LinkedAccount {
    @NotBlank(groups = OnPublish)
    String summary

    @NotNull
    String owner

    @Valid
    LinkedRegion region
}

@Entity
class LinkedRegion {
    @NotBlank(groups = OnPublish)
    String code

    @NotNull
    String name

    LinkedOffice office
}

/**
 * An office without annotations, leading back to the account and to the region it is reached through
 */
@Entity
class LinkedOffice {
    String city
    LinkedAccount account
    LinkedRegion region
}

@Entity
class FeaturedHolder {
    @NotBlank
    String name

    @Valid
    FeaturedItem featured

    static transients = ['featured']
}

/**
 * An item the provider reaches through the transient property of a holder, with a persistent association marked
 * {@code @Valid}
 */
@Entity
class FeaturedItem {
    @NotBlank
    String title

    @Valid
    FeaturedAuthor author
}

@Entity
class FeaturedAuthor {
    @NotBlank
    String name

    static belongsTo = [FeaturedItem]
}

@Entity
class AnnotatedDocument {
    @NotBlank
    String title
}

/**
 * A report, an entity of its own extending documents with annotations and a constraints block of its own
 */
@Entity
class AnnotatedReport extends AnnotatedDocument {
    @NotNull
    Integer pages

    @NotBlank(groups = OnPublish)
    String summary

    String code

    static constraints = {
        code nullable: false
    }
}

@Entity
class AnnotatedFolder {
    @NotNull
    String name

    @Valid
    AnnotatedDocument document
}

@Entity
class UnannotatedDocument {
    String title
}

/**
 * A memo, an entity of its own extending documents without annotations with an annotation
 */
@Entity
class AnnotatedMemo extends UnannotatedDocument {
    @NotNull
    Integer pages
}

@Entity
class UnannotatedFolder {
    String name
    UnannotatedDocument document
}

/**
 * A record validated in a group sequence given as a validation hint, with a rule of the constraints block
 */
@Entity
class SequencedRecord {
    @NotBlank(groups = StepA)
    String a

    @NotBlank(groups = StepB)
    String b

    String code

    static constraints = {
        code nullable: false
    }
}

/**
 * A board cascading to its tasks as GORM does
 */
@Entity
class TrackedBoard {
    String name
    List<TrackedTask> tasks

    static hasMany = [tasks: TrackedTask]
}

/**
 * A task with a basic collection marked {@code @Valid}, a persistent association whose elements are no entities
 */
@Entity
class TrackedTask {
    String name

    @Valid
    Set<TaskStatus> statuses

    static hasMany = [statuses: TaskStatus]

    static belongsTo = [TrackedBoard]
}

enum TaskStatus {

    OPEN, DONE, UNKNOWN

    @AssertTrue
    boolean isSupported() {
        this != UNKNOWN
    }
}

/**
 * A roster cascading to a member whose {@code beforeValidate} callback changes the state its group sequence provider
 * reads
 */
@Entity
class ProvidedRoster {
    String name
    ReinstatedMember member
}

@Entity
@GroupSequenceProvider(ReinstatedMemberSequenceProvider)
class ReinstatedMember {
    @NotBlank
    String name

    boolean retired

    @Null(groups = RetiredChecks)
    String desk

    static belongsTo = [ProvidedRoster]

    static constraints = {
        desk nullable: false
    }

    def beforeValidate() {
        retired = false
    }
}

class ReinstatedMemberSequenceProvider implements DefaultGroupSequenceProvider<ReinstatedMember> {

    @Override
    List<Class<?>> getValidationGroups(Class<?> klass, ReinstatedMember member) {
        List<Class<?>> sequence = [ReinstatedMember]
        if (member?.retired) {
            sequence.add(RetiredChecks)
        }
        return sequence
    }
}
