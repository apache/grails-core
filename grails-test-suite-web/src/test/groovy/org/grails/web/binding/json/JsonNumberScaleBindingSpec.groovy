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
package org.grails.web.binding.json

import grails.artefact.Artefact
import grails.databinding.DataBinder
import grails.databinding.SimpleMapDataBindingSource
import grails.databinding.events.DataBindingListenerAdapter
import grails.persistence.Entity
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.validation.Validateable
import grails.web.databinding.DataBindingUtils
import spock.lang.Specification

class JsonNumberScaleBindingSpec extends Specification implements ControllerUnitTest<NumberScaleController>, DataTest {

    private static final List<List<String>> COLLECTION_PROPERTIES = [
            ['shelf', 'books'],
            ['shelfCommand', 'books'],
            ['shelfCommand', 'bookArray'],
            ['shelfCommand', 'bookMap']
    ]

    Class<?>[] getDomainClassesToMock() {
        [Shelf, ShelfBook, ScaleRecord, TreeNode]
    }

    void "a JSON number with a scale beyond 1000 either way is a type mismatch of a command object"() {
        given:
        request.method = 'POST'
        request.json = /{"name": "order", "amount": ${value}, "quantity": ${value}}/.toString()

        when:
        final command = controller.order().command as OrderCommand

        then: 'the numbers are not bound, the other property is'
        command.name == 'order'
        command.amount == null
        command.quantity == null
        'typeMismatch' in command.errors.getFieldError('amount').codes
        'typeMismatch' in command.errors.getFieldError('quantity').codes

        where:
        value << ['1e-1001', '1e1001', '-1e-1001']
    }

    void "a JSON number with a scale of up to 1000 either way is bound to a command object as before"() {
        given:
        request.method = 'POST'
        request.json = /{"name": "order", "amount": ${value}, "quantity": 3}/.toString()

        when:
        final command = controller.order().command as OrderCommand

        then: 'the amount is bound and rounded to the scale of its constraint'
        !command.hasErrors()
        command.amount.equals(new BigDecimal(amount))
        command.quantity == 3

        where:
        value     | amount
        '12.345'  | '12.35'
        '1e-1000' | '0.00'
    }

    void "a JSON number of 1e-99999999 is a type mismatch without being converted"() {
        given: 'a body of about 40 bytes whose numbers take minutes to convert to an Integer and to round'
        request.method = 'POST'
        request.json = '{"amount": 1e-99999999, "quantity": 1e-99999999}'

        when:
        final command = controller.order().command as OrderCommand

        then:
        command.amount == null
        command.quantity == null
        'typeMismatch' in command.errors.getFieldError('amount').codes
        'typeMismatch' in command.errors.getFieldError('quantity').codes
    }

    void "a JSON number of 1e-99999999 as the id of an element of a collection is a type mismatch without being converted"() {
        given: 'a body whose id takes minutes to convert to a Long for the lookup of the element'
        request.method = 'POST'
        request.json = '{"books": [{"id": 1e-99999999}]}'

        when:
        final shelf = controller."${action}"().shelf

        then:
        shelf.books == null
        'typeMismatch' in shelf.errors.getFieldError('books').codes

        where:
        action << ['shelf', 'shelfCommand']
    }

    void "a JSON number of 1e-99999999 as the id of a domain class argument is not looked up"() {
        given: 'a body whose id takes minutes to convert to a Long for the lookup of the argument'
        request.method = 'PUT'
        request.json = json

        when:
        final record = controller.record().record

        then:
        record == null

        where:
        json << ['{"id": 1e-99999999}', '{"record": {"id": 1e-99999999}}']
    }

    void "bindData with request.JSON reports a number with a scale beyond 1000 either way as a type mismatch"() {
        given:
        request.method = 'POST'
        request.json = '{"name": "order", "amount": 1e-1001, "quantity": -1e-1001}'

        when:
        final command = controller.bindJson().command as OrderCommand

        then:
        command.name == 'order'
        command.amount == null
        command.quantity == null
        'typeMismatch' in command.errors.getFieldError('amount').codes
        'typeMismatch' in command.errors.getFieldError('quantity').codes
    }

    void "a JSON number with a scale beyond 1000 either way as the id of an element of a collection is a type mismatch"() {
        given:
        final book = new ShelfBook(title: 'saved').save(flush: true, failOnError: true)
        request.method = 'POST'
        request.json = /{"name": "shelf", "${property}": ${elementsWithIds(property, book.id, value)}}/.toString()

        when: 'a domain class with a hasMany and a command object with a list, an array and a map of a domain class are bound'
        final shelf = controller."${action}"().shelf

        then: 'the collection is not bound, the other property is'
        shelf.name == 'shelf'
        shelf."${property}" == null
        'typeMismatch' in shelf.errors.getFieldError(property).codes

        where:
        [action, property, value] << [COLLECTION_PROPERTIES, ['1e-1001', '1e1001']].combinations().collect { List target, String value -> target + value }
    }

    void "the id of an element of a collection is bound as before"() {
        given:
        final book = new ShelfBook(title: 'saved').save(flush: true, failOnError: true)
        request.method = 'POST'
        request.json = /{"name": "shelf", "${property}": ${elementsWithIds(property, book.id)}}/.toString()

        when:
        final shelf = controller."${action}"().shelf

        then:
        !shelf.hasErrors()
        (property == 'bookMap' ? shelf.bookMap.values() : shelf."${property}")*.title == ['saved']

        where:
        [action, property] << COLLECTION_PROPERTIES
    }

    void "a JSON number with a scale beyond 1000 either way as the id of a domain class argument is not looked up"() {
        given:
        new ScaleRecord(title: 'saved').save(flush: true, failOnError: true)
        GroovySpy(ScaleRecord, global: true)
        request.method = method
        request.json = json.replace('NUMBER', number)

        when:
        final record = controller.record().record

        then: 'the action gets no record, and the controller an error'
        0 * ScaleRecord.get(_)
        record == null
        controller.errors.globalErrorCount == 1

        where:
        [method, json, number] << [['POST', 'PUT'], ['{"id": NUMBER}', '{"record": {"id": NUMBER}}', '{"id": [NUMBER]}'],
                                   ['1e-1001', '1e1001']].combinations()
    }

    void "the id of a domain class argument is looked up as before"() {
        given:
        final saved = new ScaleRecord(title: 'saved').save(flush: true, failOnError: true)
        GroovySpy(ScaleRecord, global: true)
        request.method = method
        request.json = json.replace('ID', saved.id.toString())

        when:
        final record = controller.record().record

        then:
        1 * ScaleRecord.get(_)
        record?.title == title

        where:
        method | json                     | title
        'POST' | '{"id": ID}'             | 'saved'
        'PUT'  | '{"id": ID}'             | 'saved'
        'POST' | '{"record": {"id": ID}}' | 'saved'
        'PUT'  | '{"record": {"id": ID}}' | 'saved'
        'PUT'  | '{"id": 1e3}'            | null
    }

    void "a number with a scale beyond 1000 either way that a listener puts into a nested list in place is a type mismatch"() {
        given: 'a listener that turns the texts of a nested list into numbers in place, after the binder has looked into the list'
        final binder = applicationContext.getBean(DataBindingUtils.DATA_BINDER_BEAN_NAME, DataBinder)
        final listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object obj, String propertyName, Object value, Object errors) {
                if (propertyName == 'lines') {
                    ((List) ((Map) value).quantities).replaceAll { new BigDecimal(it.toString()) }
                }
                true
            }
        }
        final order = new LinesCommand()

        when:
        binder.bind(order, new SimpleMapDataBindingSource([lines: [quantities: [text]]]), listener)

        then:
        !order.lines.quantities
        'typeMismatch' in order.lines.errors.getFieldError('quantities').codes

        where:
        text << ['1e-1001', '1e1001']
    }

    void "a number with a scale of up to 1000 either way that a listener puts into a nested list in place is converted as before"() {
        given:
        final binder = applicationContext.getBean(DataBindingUtils.DATA_BINDER_BEAN_NAME, DataBinder)
        final listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object obj, String propertyName, Object value, Object errors) {
                if (propertyName == 'lines') {
                    ((List) ((Map) value).quantities).replaceAll { new BigDecimal(it.toString()) }
                }
                true
            }
        }
        final order = new LinesCommand()

        when:
        binder.bind(order, new SimpleMapDataBindingSource([lines: [quantities: [text]]]), listener)

        then:
        !order.lines.hasErrors()
        order.lines.quantities == [quantity]

        where:
        text      | quantity
        '5'       | 5
        '1e-1000' | 0
    }

    void "a number with a scale beyond 1000 either way that a listener puts into the id of a nested domain class in place is not looked up"() {
        given: 'a listener that turns the id of a nested domain class into a number in place, after the binder has looked into it'
        GroovySpy(ShelfBook, global: true)
        final binder = applicationContext.getBean(DataBindingUtils.DATA_BINDER_BEAN_NAME, DataBinder)
        final listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object obj, String propertyName, Object value, Object errors) {
                if (propertyName == 'pick') {
                    final book = (Map) ((Map) value).book
                    book.id = new BigDecimal(book.id.toString())
                }
                true
            }
        }
        final reading = new ReadingCommand()

        when:
        binder.bind(reading, new SimpleMapDataBindingSource([pick: [book: [id: text]]]), listener)

        then:
        0 * ShelfBook.get(_)
        reading.pick.book?.id == null

        where:
        text << ['1e-1001', '1e1001']
    }

    void "the id of a nested domain class that a listener puts in place is looked up as before"() {
        given:
        final saved = new ShelfBook(title: 'saved').save(flush: true, failOnError: true)
        GroovySpy(ShelfBook, global: true)
        final binder = applicationContext.getBean(DataBindingUtils.DATA_BINDER_BEAN_NAME, DataBinder)
        final listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object obj, String propertyName, Object value, Object errors) {
                if (propertyName == 'pick') {
                    final book = (Map) ((Map) value).book
                    book.id = new BigDecimal(book.id.toString())
                }
                true
            }
        }
        final reading = new ReadingCommand()

        when:
        binder.bind(reading, new SimpleMapDataBindingSource([pick: [book: [id: saved.id.toString()]]]), listener)

        then:
        (1.._) * ShelfBook.get(_)
        reading.pick.book.title == 'saved'
    }

    void "the values bound to domain classes nested at any depth are looked into once"() {
        given: 'domain classes nested to the depth, the deepest of which holds a list that counts how often it is looked into'
        final binder = applicationContext.getBean(DataBindingUtils.DATA_BINDER_BEAN_NAME, DataBinder)
        final amounts = new CountingList(1..1000)
        var node = [name: 'leaf', extra: [amounts: amounts]]
        depth.times {
            node = [name: 'node', children: [node]]
        }
        final tree = new TreeCommand()

        when:
        binder.bind(tree, new SimpleMapDataBindingSource([nodes: [node]]))
        final timesLookedInto = amounts.iterations
        var deepest = tree.nodes[0]
        depth.times {
            deepest = deepest.children[0]
        }

        then: 'the list is looked into once, as the binder checks the value of the property that holds the tree'
        !tree.hasErrors()
        deepest.name == 'leaf'
        deepest.extra.amounts.size() == 1000
        timesLookedInto == 1

        where:
        depth << [0, 10, 20]
    }

    private static String elementsWithIds(String property, Object... ids) {
        final elements = ids.toList().withIndex().collect { Object id, int i ->
            property == 'bookMap' ? /"b${i}": {"id": ${id}}/ : /{"id": ${id}}/
        }
        property == 'bookMap' ? "{${elements.join(', ')}}" : "[${elements.join(', ')}]"
    }
}

class OrderCommand implements Validateable {

    String name
    BigDecimal amount
    Integer quantity

    static constraints = {
        amount nullable: true, scale: 2
        quantity nullable: true
    }
}

@Artefact('Controller')
class NumberScaleController {

    def order(OrderCommand command) {
        [command: command]
    }

    def bindJson() {
        final order = new OrderCommand()
        bindData(order, request.JSON)
        [command: order]
    }

    def shelf() {
        final shelf = new Shelf()
        bindData(shelf, request)
        [shelf: shelf]
    }

    def shelfCommand(ShelfCommand command) {
        [shelf: command]
    }

    def record(ScaleRecord record) {
        [record: record]
    }
}

@Entity
class Shelf {

    String name

    static hasMany = [books: ShelfBook]
}

@Entity
class ShelfBook {

    String title
}

class ShelfCommand implements Validateable {

    String name
    List<ShelfBook> books
    ShelfBook[] bookArray
    Map<String, ShelfBook> bookMap

    static constraints = {
        bookArray nullable: true
        bookMap nullable: true
    }
}

@Entity
class ScaleRecord {

    String title
}

class LinesCommand implements Validateable {

    OrderLines lines
}

class OrderLines implements Validateable {

    List<Integer> quantities
}

class ReadingCommand implements Validateable {

    BookPick pick
}

class BookPick implements Validateable {

    ShelfBook book
}

@Entity
class TreeNode {

    String name
    Map extra
    List<TreeNode> children

    static hasMany = [children: TreeNode]
}

class TreeCommand implements Validateable {

    List<TreeNode> nodes
}

class CountingList extends ArrayList<Object> {

    int iterations

    CountingList(Collection<?> elements) {
        super(elements)
    }

    @Override
    Iterator<Object> iterator() {
        iterations++
        super.iterator()
    }
}
