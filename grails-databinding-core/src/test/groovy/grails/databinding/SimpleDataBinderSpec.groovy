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
package grails.databinding

import grails.databinding.converters.ValueConverter
import grails.databinding.errors.BindingError
import grails.databinding.events.DataBindingListener
import grails.databinding.events.DataBindingListenerAdapter
import org.grails.databinding.IndexedPropertyReferenceDescriptor
import org.grails.databinding.converters.ConversionService
import org.grails.databinding.converters.DateConversionHelper
import org.grails.databinding.converters.LocalDateTimeConverter
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Specification
import spock.lang.Unroll

import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class SimpleDataBinderSpec extends Specification {

    void 'Test binding to dynamically typed properties'() {
        given:
        def binder = new SimpleDataBinder()
        def w = new Widget()

        when:
        binder.bind(w, new SimpleMapDataBindingSource(alpha: 1, beta: 2))

        then:
        w.alpha == 1
        w.beta == 2
    }

    void 'Test binding to dynamically typed inherited properties'() {
        given:
        def binder = new SimpleDataBinder()
        def g = new Gadget()

        when:
        binder.bind(g, new SimpleMapDataBindingSource([alpha: 1, beta: 2, gamma: 3]))

        then:
        g.alpha == 1
        g.beta == 2
        g.gamma == 3
    }

    @PendingFeature(reason = 'gadget is null')
    void 'Test binding to nested properties with dotted path syntax'() {
        given:
        def binder = new SimpleDataBinder()
        def f = new Fidget()

        when:
        binder.bind(f, new SimpleMapDataBindingSource([name: 'Stuff', 'gadget.gamma': 42, 'gadget.alpha': 43]))

        then:
        f.name == 'Stuff'
        f.gadget.gamma == 42
        f.gadget.alpha == 43
        f.gadget.beta == null
    }

    void 'Test binding nested Maps'() {
        given:
        def binder = new SimpleDataBinder()
        def f = new Fidget()

        when:
        binder.bind f, new SimpleMapDataBindingSource([name: 'Stuff', gadget: [gamma: 42, alpha: 43]])

        then:
        f.name == 'Stuff'
        f.gadget.gamma == 42
        f.gadget.alpha == 43
        f.gadget.beta == null
    }

    void 'Test binding String to Integer'() {
        given:
        def binder = new SimpleDataBinder()
        def w = new Widget()

        when:
        binder.bind(w, new SimpleMapDataBindingSource([alpha: 1, beta: 2, delta: '42']))

        then:
        w.alpha == 1
        w.beta == 2
        w.delta == 42
    }

    void 'Test binding Integer to Number'() {
        given: def binder = new SimpleDataBinder()
        def w = new Widget()

        when:
        binder.bind(w, new SimpleMapDataBindingSource([epsilon: 42]))

        then:
        w.epsilon == 42
    }

    void 'Test binding array of String to a Set of Strings'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new Widget()

        when:
        binder.bind obj, new SimpleMapDataBindingSource([widgetChildren: ['Child 1', 'Child 2', 'Child 3'] as String[]])

        then:
        3 == obj.widgetChildren?.size()
        'Child 1' in obj.widgetChildren
        'Child 2' in obj.widgetChildren
        'Child 3' in obj.widgetChildren
    }

    void 'Test date binding'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new DateContainer()
        def nowUtilDate = new Date()
        def nowSqlDate = new java.sql.Date(nowUtilDate.time)
        def localDateTime = "2013-04-15T21:26:31.973"
        def nowCalendar = Calendar.instance

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([utilDate: nowUtilDate, sqlDate: nowSqlDate, calendar: nowCalendar, localDateTime: localDateTime]))

        then:
        obj.utilDate == nowUtilDate
        obj.sqlDate == nowSqlDate
        obj.calendar == nowCalendar
        obj.localDateTime == null

        when:
        binder.registerConverter(new LocalDateTimeConverter())
        binder.bind(obj, new SimpleMapDataBindingSource([localDateTime: "2013-04-15T21:26:31.974"]))

        then:
        obj.localDateTime == LocalDateTime.parse("2013-04-15T21:26:31.974", DateTimeFormatter.ISO_LOCAL_DATE_TIME)
    }

    @Issue('GRAILS-10925')
    void 'Test binding a Date to a Date property marked with @BindingFormat'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new DateContainer()
        def nowDate = new Date()

        when:
        binder.bind obj, [formattedUtilDate: nowDate] as SimpleMapDataBindingSource

        then:
        obj.formattedUtilDate == nowDate
    }

    void 'Test listener is notified for properties in nested maps'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new DateContainer()
        def afterBindingEvents = []
        def listener = new DataBindingListenerAdapter() {
            void afterBinding(o, String propertyName, errors) {
                afterBindingEvents << [object: o, propertyName: propertyName]
            }
        }
        def f = new Fidget()

        when:
        binder.bind f, new SimpleMapDataBindingSource([name: 'Stuff', gadget: [gamma: 42, alpha: 43]]), listener

        then:
        f.name == 'Stuff'
        f.gadget.gamma == 42
        f.gadget.alpha == 43
        f.gadget.beta == null
        afterBindingEvents.size() == 4
        afterBindingEvents.find { it.object.is(f) && it.propertyName == 'name' }
        afterBindingEvents.find { it.object.is(f) && it.propertyName == 'gadget' }
        afterBindingEvents.find { it.object.is(f.gadget) && it.propertyName == 'alpha' }
        afterBindingEvents.find { it.object.is(f.gadget) && it.propertyName == 'gamma' }
    }

    void 'Test invalid date format'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new DateContainer()
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }

        when:
        binder.bind obj, new SimpleMapDataBindingSource([formattedUtilDate: 'BAD']), listener

        then:
        obj.formattedUtilDate == null
        bindingErrors.size() == 1
        bindingErrors[0].rejectedValue == 'BAD'
        bindingErrors[0].cause.message == 'Unparseable date: "BAD"'
    }

    void 'Test binding string to date'() {
        given:
        def binder = new SimpleDataBinder()
        binder.registerConverter new DateConversionHelper(formatStrings: ['yyyy-MM-dd HH:mm:ss.S',"yyyy-MM-dd'T'HH:mm:ss'Z'","yyyy-MM-dd HH:mm:ss.S z","yyyy-MM-dd'T'HH:mm:ss.SSSX"])

        def obj = new DateContainer()

        when:
        binder.bind obj, new SimpleMapDataBindingSource([utilDate: '2013-04-15 21:26:31.973', formattedUtilDate: '11151969'])
        final Calendar calendar = Calendar.getInstance()
        calendar.setTime(obj.utilDate)

        then:
        Calendar.APRIL == calendar.get(Calendar.MONTH)
        15 == calendar.get(Calendar.DAY_OF_MONTH)
        2013 == calendar.get(Calendar.YEAR)
        21 == calendar.get(Calendar.HOUR_OF_DAY)
        26 == calendar.get(Calendar.MINUTE)
        31 == calendar.get(Calendar.SECOND)

        when:
        calendar.setTime(obj.formattedUtilDate)

        then:
        Calendar.NOVEMBER == calendar.get(Calendar.MONTH)
        15 == calendar.get(Calendar.DAY_OF_MONTH)
        1969 == calendar.get(Calendar.YEAR)

        when:
        obj.utilDate = null
        binder.bind obj, new SimpleMapDataBindingSource([utilDate: "2011-03-12T09:24:22Z"])
        calendar.setTime(obj.utilDate)

        then:
        Calendar.MARCH == calendar.get(Calendar.MONTH)
        12 == calendar.get(Calendar.DAY_OF_MONTH)
        2011 == calendar.get(Calendar.YEAR)
        9 == calendar.get(Calendar.HOUR_OF_DAY)
        24 == calendar.get(Calendar.MINUTE)
        22 == calendar.get(Calendar.SECOND)
    }

    void 'Test structured date binding'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new DateContainer()
        Calendar calendar = Calendar.getInstance()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([utilDate_month: '11',
                                                         utilDate_day: '15',
                                                         utilDate_year: '1969',
                                                         calendar_month: '4',
                                                         calendar_day: '21',
                                                         calendar_year: '2049',
                                                         sqlDate_month: '6',
                                                         sqlDate_day: '14',
                                                         sqlDate_year: '1937',
                                                         sqlDate: 'struct',
                                                         calendar: 'struct',
                                                         utilDate: 'struct']))
        def utilDate = obj.utilDate
        calendar.setTime(utilDate)

        then:
        Calendar.NOVEMBER == calendar.get(Calendar.MONTH)
        15 == calendar.get(Calendar.DAY_OF_MONTH)
        1969 == calendar.get(Calendar.YEAR)

        when:
        calendar.setTime(obj.sqlDate)

        then:
        Calendar.JUNE == calendar.get(Calendar.MONTH)
        14 == calendar.get(Calendar.DAY_OF_MONTH)
        1937 == calendar.get(Calendar.YEAR)

        when:
        def cal = obj.calendar

        then:
        Calendar.APRIL == cal.get(Calendar.MONTH)
        21 == cal.get(Calendar.DATE)
        2049 == cal.get(Calendar.YEAR)

        when:
        obj.utilDate = obj.calendar = obj.sqlDate = null
        binder.bind(obj, new SimpleMapDataBindingSource([utilDate_month: '11',
                                                         utilDate_day: '15',
                                                         utilDate_year: '1969',
                                                         calendar_month: '4',
                                                         calendar_day: '21',
                                                         calendar_year: '2049',
                                                         sqlDate_month: '6',
                                                         sqlDate_day: '14',
                                                         sqlDate_year: '1937',
                                                         sqlDate: 'date.struct',
                                                         calendar: 'date.struct',
                                                         utilDate: 'date.struct']))
        calendar.setTime(obj.utilDate)

        then:
        Calendar.NOVEMBER == calendar.get(Calendar.MONTH)
        15 == calendar.get(Calendar.DAY_OF_MONTH)
        1969 == calendar.get(Calendar.YEAR)

        when:
        calendar.setTime(obj.sqlDate)

        then:
        Calendar.JUNE == calendar.get(Calendar.MONTH)
        14 == calendar.get(Calendar.DAY_OF_MONTH)
        1937 == calendar.get(Calendar.YEAR)

        when:
        cal = obj.calendar

        then:
        Calendar.APRIL == cal.get(Calendar.MONTH)
        21 == cal.get(Calendar.DATE)
        2049 == cal.get(Calendar.YEAR)

        when:
        obj.utilDate = obj.calendar = obj.sqlDate = null
        binder.bind(obj, new SimpleMapDataBindingSource([utilDate_month: '11',
                                                         utilDate_day: '15',
                                                         utilDate_year: '1969',
                                                         calendar_month: '4',
                                                         calendar_day: '21',
                                                         calendar_year: '2049',
                                                         sqlDate_month: '6',
                                                         sqlDate_day: '14',
                                                         sqlDate_year: '1937',
                                                         sqlDate: 'struct',
                                                         calendar: 'struct',
                                                         utilDate: 'struct']), null, ['sqlDate', 'utilDate'])
        utilDate = obj.utilDate
        cal = obj.calendar

        then:
        utilDate == null
        Calendar.APRIL == cal.get(Calendar.MONTH)
        21 == cal.get(Calendar.DATE)
        2049 == cal.get(Calendar.YEAR)
    }

    void 'Test struct binding to a list'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new DateCollection()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([
                'dates[0]'      : 'struct',
                'dates[0]_day'  : '09',
                'dates[0]_month': '11',
                'dates[0]_year' : '2012',
                'dates[1]'      : 'struct',
                'dates[1]_day'  : '13',
                'dates[1]_month': '12',
                'dates[1]_year' : '2012',
        ]))
        def dates = obj.dates

        then:
        dates == [new SimpleDateFormat('yyyy-MM-d').parse("2012-11-9"), new SimpleDateFormat('yyyy-MM-d').parse("2012-12-13")]
    }

    void 'Test binding String to enum'() {
        given:
        def binder = new SimpleDataBinder()
        def user = new SystemUser()

        when:
        binder.bind user, new SimpleMapDataBindingSource([role: 'ADMIN'])

        then:
        user.role == Role.ADMIN

        when:
        binder.bind user, new SimpleMapDataBindingSource([role: null])

        then:
        user.role == null

        when:
        binder.bind user, new SimpleMapDataBindingSource([role: 'BAD'])

        then:
        user.role == null

        when:
        binder.bind user, new SimpleMapDataBindingSource([role: 'USER'])

        then:
        user.role == Role.USER
    }

    void 'Test special boolean handling'() {
        given:
        def binder = new SimpleDataBinder()
        def factory = new Factory()
        factory.isActive = true

        when:
        binder.bind factory, new SimpleMapDataBindingSource([_isActive: ''])

        then:
        !factory.isActive

        when:
        // the underscore one should be ignored since the real one is present
        binder.bind factory, new SimpleMapDataBindingSource([isActive: true, _isActive: ''])

        then:
        factory.isActive
    }

    void 'Test binding to a List with a combination of Map values and instances of the actual type contained in the List '() {
        given:
        def binder = new SimpleDataBinder()
        def bindingSource = [:]
        bindingSource.name = 'My Factory'

        // this list contains Maps and a Widget instance.  The Maps should be transformed into Widget instances
        bindingSource.widgets = [widget:[[alpha: 'alpha 1', beta: 'beta 1'], new Widget(alpha: 'alpha 2', beta: 'beta 2'), [alpha: 'alpha 3', beta: 'beta 3']]]
        def factory = new Factory()

        when:
        binder.bind factory, new SimpleMapDataBindingSource(bindingSource)

        then:
        factory.name == 'My Factory'
        factory.widgets.size() == 3
        factory.widgets[0] instanceof Widget
        factory.widgets[1] instanceof Widget
        factory.widgets[2] instanceof Widget
        factory.widgets[0].alpha == 'alpha 1'
        factory.widgets[0].beta == 'beta 1'
        factory.widgets[1].alpha == 'alpha 2'
        factory.widgets[1].beta == 'beta 2'
        factory.widgets[2].alpha == 'alpha 3'
        factory.widgets[2].beta == 'beta 3'
    }

    void 'Test binding to a Set of Integer'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()

        when:
        binder.bind widget, new SimpleMapDataBindingSource([numbers: ['4', '5', '6']])

        then:
        widget.numbers.size() == 3
        widget.numbers.contains 4
        widget.numbers.contains 5
        widget.numbers.contains 6

        when:
        widget.numbers = [1, 2, 3]
        binder.bind widget, new SimpleMapDataBindingSource([numbers: ['4', '5', '6']])

        then:
        widget.numbers.size() == 3
        widget.numbers.contains 4
        widget.numbers.contains 5
        widget.numbers.contains 6
    }

    void 'Test binding to an array of Integer'() {
        given:
        def widget = new Widget()
        def binder = new SimpleDataBinder()

        when:
        binder.bind widget, new SimpleMapDataBindingSource(['integers[0]': 42, 'integers[1]': '2112'])

        then:
        widget.integers.length == 2
        widget.integers[0] == 42
        widget.integers[1] == 2112
    }

    void 'Test binding ranges'() {
        given:
        def widget = new Widget()
        def binder = new SimpleDataBinder()

        when:
        binder.bind widget, new SimpleMapDataBindingSource([validNumbers: 3..5])

        then:
        widget.validNumbers == 3..5

        when:
        binder.bind widget, new SimpleMapDataBindingSource([validNumbers: null])

        then:
        widget.validNumbers == null

        when:
        binder.bind widget, new SimpleMapDataBindingSource([validNumbers: 1..5])

        then:
        widget.validNumbers == 1..5

        when:
        binder.bind widget, new SimpleMapDataBindingSource([byteArray: 3..7])

        then:
        widget.byteArray.length == 5
        widget.byteArray == ([3,4,5,6,7] as byte[])
    }

    void 'Test auto grow collection limit'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()
        binder.autoGrowCollectionLimit = 3

        when:
        binder.bind widget, new SimpleMapDataBindingSource(['integers[5]': 50, 'integers[0]': 10, 'integers[3]': 30, 'integers[2]': 20])

        then:
        widget.integers.length == 3
        widget.integers[0] == 10
        widget.integers[1] == null
        widget.integers[2] == 20

        when:
        binder.bind widget, new SimpleMapDataBindingSource(['names[5]': 'five', 'names[0]': 'zero', 'names[3]': 'three', 'names[2]': 'two'])

        then:
        widget.names.size() == 3
        widget.names[0] == 'zero'
        widget.names[1] == null
        widget.names[2] == 'two'
    }

    void 'Test @BindUsing on a List<Integer>'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()

        when:
        binder.bind widget, [listOfIntegers: '4'] as SimpleMapDataBindingSource

        then:
        widget.listOfIntegers == [0, 1, 2, 3]
    }

    @Issue('GRAILS-10853')
    void 'Test adding new elements to a Set using indexed properties'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()

        when:
        binder.bind widget, ['factories[2]': [name: 'Tres'], 'factories[0]': [name: 'Uno'], 'factories[1]': [name: 'Dos']] as SimpleMapDataBindingSource

        then:
        widget.factories.size() == 3
        widget.factories.find { it.name == 'Uno' }
        widget.factories.find { it.name == 'Dos' }
        widget.factories.find { it.name == 'Tres' }
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers binds the first as the index and the second as a key of that element'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()

        when:
        binder.bind table, new SimpleMapDataBindingSource([
                'columns[0][data]': 'id', 'columns[0][name]': 'Id', 'columns[1][data]': 'title',
                'columns[1][search][value]': 'x'
        ])

        then:
        table.columns.size() == 2
        table.columns[0] == [data: 'id', name: 'Id']
        table.columns[1].data == 'title'
        table.columns[1]['search[value]'] == 'x'
    }

    @Issue('https://github.com/apache/grails-core/issues/17361')
    void 'A listener that throws from beforeBinding is a binding error for a write into a held #kind, as for an ordinary property'() {
        given:
        def errors = []
        def after = []
        def throwing = new DataBindingListenerAdapter() {
            @Override
            Boolean beforeBinding(Object target, String propertyName, Object value, Object errorsHolder) {
                throw new IllegalStateException('listener failed')
            }

            @Override
            void afterBinding(Object target, String propertyName, Object errorsHolder) {
                after << propertyName
            }

            @Override
            void bindingError(BindingError error, Object errorsHolder) {
                errors << error.propertyName
            }
        }
        def table = new IndexedTable(columns: columns, rows: rows, other: 'before')

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource([(name): 'new', other: 'ok']), throwing)

        then:
        noExceptionThrown()
        errors.contains(name)
        errors.contains('other')
        table.columns == (columns == null ? null : [[data: 'old']])
        table.rows == (rows == null ? null : [['old']])
        after.isEmpty()

        where:
        kind   | name              | columns          | rows
        'map'  | 'columns[0][data]' | [[data: 'old']] | null
        'list' | 'rows[0][0]'      | null             | [['old']]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers binds the properties of a typed element'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()

        when:
        binder.bind table, new SimpleMapDataBindingSource(['factories[1][name]': 'Dos', 'factories[0][name]': 'Uno'])

        then:
        table.factories*.name == ['Uno', 'Dos']
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers adds to an element given as a map and quoted keys work'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()

        when:
        binder.bind table, new SimpleMapDataBindingSource(['columns[0]': [data: 'id'], "columns[0]['name']": 'Id'])

        then:
        table.columns == [[data: 'id', name: 'Id']]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    @Unroll
    void 'The quoted and the unquoted spelling of one map index are entries of one element: #names'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()

        when:
        binder.bind table, new SimpleMapDataBindingSource(source)

        then:
        table.cells == [a: [x: '1', y: '2']]

        where:
        names                                       | source
        'quoted then unquoted'                      | ["cells['a'][x]": '1', 'cells[a][y]': '2']
        'unquoted then quoted'                      | ['cells[a][x]': '1', "cells['a'][y]": '2']
        'double quoted then unquoted'               | ['cells["a"][x]': '1', 'cells[a][y]': '2']
        'both quoted'                               | ["cells['a'][x]": '1', "cells['a'][y]": '2']
        'an element given as a map and a quoted key' | ['cells[a]': [x: '1'], "cells['a'][y]": '2']
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers writes into a map the object already holds'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable(columns: [[data: 'old', keep: 'me']])

        when:
        binder.bind table, new SimpleMapDataBindingSource(['columns[0][data]': 'new'])

        then: 'the entry is replaced and the others stay'
        table.columns == [[data: 'new', keep: 'me']]
    }

    private static final Map<String, Map> HELD_CONTAINERS = [
        'a list of maps' : [prefix: 'columns[0]', keys: ['data', 'other'], values: ['new', 'new2'], isMap: true, read: { IndexedTable t -> t.columns[0] }],
        'a map of maps'  : [prefix: 'cells[a]', keys: ['data', 'other'], values: ['new', 'new2'], isMap: true, read: { IndexedTable t -> t.cells.a }],
        'a list of lists': [prefix: 'rows[0]', keys: ['0', '1'], values: [8, 9], isMap: false, read: { IndexedTable t -> t.rows[0] }],
    ]

    @Unroll
    void 'A name with two indexers writes into #container through the listener, which #mode, for #count entries'() {
        given:
        Map definition = HELD_CONTAINERS[container]
        List<String> keys = definition.keys.take(count)
        List values = definition.values.take(count)
        Set<String> vetoed = mode == 'vetoes every write' ? keys as Set : mode == 'vetoes the second key' ? (keys.drop(1) as Set) : ([] as Set)
        IndexedTable table = new IndexedTable(columns: [[data: 'old', other: 'old']], cells: [a: [data: 'old', other: 'old']], rows: [[1, 2]])
        List<String> events = []
        DataBindingListener listener = mode == 'is absent' ? null : new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object target, String propertyName, Object value, Object errors) {
                events << "before ${propertyName}=${value}".toString()
                !vetoed.contains(propertyName)
            }

            void afterBinding(Object target, String propertyName, Object errors) {
                events << "after ${propertyName}".toString()
            }
        }
        Map<String, Object> source = new LinkedHashMap<String, Object>()
        keys.eachWithIndex { String key, int i -> source.put("${definition.prefix}[${key}]".toString(), values[i]) }

        and: 'what the held map or list holds once every write that the listener accepts is made'
        def expected = definition.isMap ? [data: 'old', other: 'old'] : [1, 2]
        keys.eachWithIndex { String key, int i ->
            if (!vetoed.contains(key)) {
                if (definition.isMap) {
                    expected[key] = values[i]
                } else {
                    expected[key.toInteger()] = values[i]
                }
            }
        }

        when:
        if (listener == null) {
            new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(source))
        } else {
            new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(source), listener)
        }

        then: 'a veto leaves that key as it was, and the listener is asked about each key once'
        definition.read.call(table) == expected
        events == (mode == 'is absent' ? [] : keys.indexed().collectMany { int i, String key -> ["before ${key}=${values[i]}".toString(), "after ${key}".toString()] })

        where:
        [container, mode, count] << [HELD_CONTAINERS.keySet().toList(), ['is absent', 'observes', 'vetoes every write', 'vetoes the second key'], [1, 2]].combinations()
            .findAll { c, m, n -> !(m == 'vetoes the second key' && n == 1) }
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers keeps the data source setting of the caller'() {
        given:
        def binder = new RecordingBinder()
        def table = new IndexedTable()
        def source = new SimpleMapDataBindingSource(['ignored[0][name]': 'x', 'columns[0][data]': 'id'])
        source.dataSourceAware = aware

        when:
        binder.bind table, source

        then:
        binder.seenDataSourceAware.every { it == aware }
        !binder.seenDataSourceAware.isEmpty()

        where:
        aware << [false, true]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with a space in the second index is skipped and does not stop the bind'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()

        when:
        binder.bind table, new SimpleMapDataBindingSource(['ignored[0][first name]': 'x', 'columns[0][data]': 'id'])

        then:
        table.columns == [[data: 'id']]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers applies to an object that the source supplies for the element'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()
        def factory = new Factory(name: 'Uno')

        when:
        binder.bind table, new SimpleMapDataBindingSource(['factories[0]': factory, 'factories[0][isActive]': true])

        then: 'the supplied factory keeps its identity and its other fields'
        table.factories.size() == 1
        table.factories[0].is(factory)
        factory.name == 'Uno'
        factory.isActive
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers does not write into a held map of a property the bind may not change'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable(columns: [[data: 'old']])

        when:
        binder.bind table, new SimpleMapDataBindingSource(['columns[0][data]': 'new']), whiteList, blackList

        then:
        table.columns == [[data: expected]]

        where:
        whiteList         | blackList     || expected
        null              | null          || 'new'
        ['columns']       | null          || 'new'
        ['factories']     | null          || 'old'
        null              | ['columns']   || 'old'
        ['columns']       | ['columns']   || 'old'
    }

    void 'A name with two indexers whose write the held map refuses is a binding error, and the other field still binds'() {
        given:
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        def table = new IndexedTable(columns: [Collections.unmodifiableMap([data: 'old'])], other: 'before')

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['columns[0][data]': 'new', other: 'ok']), listener)

        then: 'the map the object holds is as it was, and the field next to it was bound'
        table.columns == [[data: 'old']]
        table.other == 'ok'

        and: 'the refused write is reported with the name that was supplied'
        bindingErrors.size() == 1
        bindingErrors[0].propertyName == 'columns[0][data]'
        bindingErrors[0].rejectedValue == 'new'
        bindingErrors[0].cause instanceof UnsupportedOperationException
    }

    void 'A name with two indexers is written into the element that the whole value of the property supplied with it holds, in either order'() {
        given:
        def old = [data: 'old']
        def table = new IndexedTable(columns: [old])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(source))

        then: 'the replacement is bound first and takes the entry, and the element that the property held before is as it was'
        table.columns == [[data: 'new', keep: 'x']]
        old == [data: 'old']

        where:
        source << [
                ['columns': [[data: 'replacement', keep: 'x']], 'columns[0][data]': 'new'],
                ['columns[0][data]': 'new', 'columns': [[data: 'replacement', keep: 'x']]]
        ]
    }

    void 'A name with two indexers is written into the map that the whole value of the property supplied with it holds'() {
        given:
        def old = [data: 'old']
        def table = new IndexedTable(cells: [a: old])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': [a: [data: 'replacement', keep: 'x']], 'cells[a][data]': 'new']))

        then:
        table.cells == [a: [data: 'new', keep: 'x']]
        old == [data: 'old']
    }

    void 'A name with two indexers makes the element when the whole value of the property supplied with it holds none at the index'() {
        given:
        def table = new IndexedTable(columns: [[data: 'old']])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['columns': [], 'columns[0][data]': 'new']))

        then: 'the replacement list is empty, so the entries are the element at the index, as for a name with one indexer'
        table.columns == [[data: 'new']]
    }

    void 'A name with two indexers next to the whole property and the element itself binds each key once, as without the whole property'() {
        given:
        def writes = []
        def listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object target, String propertyName, Object value, Object errors) {
                if (propertyName == 'data') {
                    writes << value
                }
                true
            }
        }
        def withWhole = new IndexedTable(columns: [[data: 'old']])
        def without = new IndexedTable(columns: [[data: 'old']])

        when:
        new SimpleDataBinder().bind(withWhole, new SimpleMapDataBindingSource(['columns': [[data: 'r']], 'columns[0]': [data: 's'], 'columns[0][data]': 'n']), listener)
        int writesWithWhole = writes.size()
        writes.clear()
        new SimpleDataBinder().bind(without, new SimpleMapDataBindingSource(['columns[0]': [data: 's'], 'columns[0][data]': 'n']), listener)

        then: 'the key is written once in both, and the whole value changes nothing about the element the request names'
        writesWithWhole == 1
        writes.size() == 1
        withWhole.columns == without.columns
    }

    void 'A name with two indexers does not change the value that the request supplied for the whole property'() {
        given:
        def replacement = [data: 'replacement']
        def supplied = ['columns': [replacement], 'columns[0][data]': 'new']
        def first = new IndexedTable(columns: [[data: 'old']])
        def second = new IndexedTable(columns: [[data: 'old']])

        when: 'the same request is bound to two objects'
        new SimpleDataBinder().bind(first, new SimpleMapDataBindingSource(supplied))
        new SimpleDataBinder().bind(second, new SimpleMapDataBindingSource(supplied))

        then: 'the value the request holds is as it was, and both objects got the same result'
        replacement == [data: 'replacement']
        first.columns == [[data: 'new']]
        second.columns == [[data: 'new']]
    }

    void 'A whole property that cannot be converted is a binding error, and the list is rebuilt from a name with two indexers next to it'() {
        given:
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        def old = [data: 'old']
        def table = new IndexedTable(columns: [old])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['columns': 'abc', 'columns[0][data]': 'new']), listener)

        then: 'the binder empties the list before it converts the value, so the entry makes a new element and the old element is as it was'
        table.columns == [[data: 'new']]
        old == [data: 'old']
        bindingErrors*.propertyName == ['columns']
    }

    void 'A name with two indexers does not change the inner list or the sorted map that the request supplied for the whole property'() {
        given:
        def innerList = [1, 2]
        def innerMap = new TreeMap([b: 'x'])
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['rows': [innerList], 'rows[0][1]': 'x', 'cells': [a: innerMap], 'cells[a][c]': 'y']))

        then: 'the request keeps its own list and map, and the object got the entries'
        innerList == [1, 2]
        innerMap == new TreeMap([b: 'x'])
        table.rows == [[1, 'x']]
        table.cells == [a: [b: 'x', c: 'y']]
    }

    void 'A name with two indexers does not change the element of a whole property that the request supplied as an array'() {
        given:
        def inner = [other: 1]
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['columns': [inner] as Object[], 'columns[0][data]': 'new']))

        then: 'the request keeps its own element, and the object got the entries'
        inner == [other: 1]
        table.columns == [[other: 1, data: 'new']]
    }

    void 'A name with two indexers writes into the element of a whole map whose key is not text, and does not add a second one'() {
        given:
        def inner = [b: 'x']
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': [(1): inner], 'cells[1][c]': 'y']))

        then: 'the index is matched to the key by its text: one element, with the entries, and the request keeps its own'
        inner == [b: 'x']
        table.cells.size() == 1
        table.cells.values().first() == [b: 'x', c: 'y']
    }

    void 'A name with two indexers takes the element of the exact key when a whole map has a number and a text with the same text'() {
        given:
        def number = [b: 'A']
        def text = [b: 'B']
        def whole = new LinkedHashMap()
        whole.put(1, number)
        whole.put('1', text)
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': whole, 'cells[1][c]': 'y']))

        then: 'the element of the text key is the one that is copied, and the request keeps both of its own'
        number == [b: 'A']
        text == [b: 'B']
    }

    void 'A name with two indexers writes into the element that the object holds under a key that is not text, without a whole value'() {
        given:
        def table = new IndexedTable()
        table.cells = [:]
        table.cells.put(1, [b: 'x'])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells[1][c]': 'y']))

        then: 'the index is matched to the key by its text: one element with both entries, not a second one'
        table.cells.size() == 1
        table.cells.values().first() == [b: 'x', c: 'y']
    }

    void 'A name with two indexers next to a sorted map as the whole value keeps the sorted map and its comparator'() {
        given:
        def inner = [b: 'A']
        def sorted = new TreeMap<String, Map>(String.CASE_INSENSITIVE_ORDER)
        sorted.put('x', inner)
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['sortedCells': sorted, 'sortedCells[X][c]': 'y']))

        then: 'the whole value binds as the sorted map it is, the entries are in the element it holds, and the request keeps its own'
        table.sortedCells instanceof SortedMap
        table.sortedCells.comparator() == String.CASE_INSENSITIVE_ORDER
        inner == [b: 'A']
        table.sortedCells.size() == 1
        table.sortedCells.values().first() == [b: 'A', c: 'y']
    }

    void 'A name with two indexers next to a sorted map of numbers as the whole value matches the key by its text'() {
        given:
        def inner = [b: 'A']
        def sorted = new TreeMap()
        sorted.put(1, inner)
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': sorted, 'cells[1][c]': 'y']))

        then: 'the key is found without the sorted map comparing it to the text, and the request keeps its own element'
        inner == [b: 'A']
        table.cells.size() == 1
        table.cells.values().first() == [b: 'A', c: 'y']
    }

    void 'A name with two indexers does not write into a whole map whose clone is the map itself'() {
        given:
        def inner = [b: 'A']
        def whole = new SharingMap()
        whole.put('1', inner)
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': whole, 'cells[1][c]': 'y']))

        then: 'a clone that returns the map itself is no copy, so the request keeps both its map and its element'
        whole == ['1': [b: 'A']]
        inner == [b: 'A']
    }

    void 'A name with two indexers whose index no key of a whole map of numbers has adds the entry, as before'() {
        given:
        def inner = [a: 1]
        def sorted = new TreeMap()
        sorted.put(1, inner)
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': sorted, 'cells[abc][c]': 'y']))

        then: 'the entry is added to the element that the property holds, and the request keeps its own map and element'
        sorted.size() == 1
        inner == [a: 1]
        table.cells.size() == 2
        table.cells['abc'] == [c: 'y']
    }

    void 'A name with two indexers next to a map of an enum key binds whatever the index, and leaves the request as it was'() {
        given:
        def inner = [a: 1]
        def whole = new EnumMap(java.util.concurrent.TimeUnit)
        whole.put(java.util.concurrent.TimeUnit.SECONDS, inner)
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': whole, 'cells[zzz][c]': 'y']))

        then:
        whole.size() == 1
        inner == [a: 1]
        table.cells['zzz'] == [c: 'y']
    }

    void 'A name with two indexers next to a whole map whose clone is null binds as for any map'() {
        given:
        def whole = new NullCloneMap()
        whole.put('1', [a: 1])
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': whole, 'cells[1][c]': 'y']))

        then:
        table.cells == ['1': [a: 1, c: 'y']]
    }

    void 'A name with two indexers next to a sorted map whose comparator fails on the text binds, and leaves the request as it was'() {
        given:
        def inner = [b: 1]
        def whole = new TreeMap({ a, b -> Integer.parseInt(a.toString()) <=> Integer.parseInt(b.toString()) } as Comparator)
        whole.put('7', inner)
        def table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells': whole, 'cells[abc][c]': 'y']))

        then: 'a comparator that cannot take the text is no reason to fail the bind: the entry is added to the element the property holds'
        whole.size() == 1
        inner == [b: 1]
        table.cells['abc'] == [c: 'y']
    }

    void 'A name with two indexers whose write the held list refuses is a binding error, and the other field still binds'() {
        given:
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        def table = new IndexedTable(rows: [Collections.unmodifiableList(['old'])], other: 'before')

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['rows[0][0]': 'new', other: 'ok']), listener)

        then:
        table.rows == [['old']]
        table.other == 'ok'

        and:
        bindingErrors.size() == 1
        bindingErrors[0].propertyName == 'rows[0][0]'
        bindingErrors[0].rejectedValue == 'new'
        bindingErrors[0].cause instanceof UnsupportedOperationException
    }

    void 'A name with two indexers whose write the held list refuses after it grew leaves the list as it was'() {
        given:
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        List<Object> inner = Collections.checkedList(new ArrayList<Object>(), Integer)
        def table = new IndexedTable(rows: [inner], other: 'before')

        when: 'the list takes the positions it grows by, and refuses the value at the last one'
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['rows[0][3]': 'x', other: 'ok']), listener)

        then:
        inner.isEmpty()
        table.other == 'ok'
        bindingErrors*.propertyName == ['rows[0][3]']
    }

    void 'A name with two indexers asks the listener before each write into a held map, and a veto leaves that key as it was'() {
        given:
        def asked = []
        def listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object target, String propertyName, Object value, Object errors) {
                asked << ('before ' + propertyName)
                propertyName != 'data'
            }

            void afterBinding(Object target, String propertyName, Object errors) {
                asked << ('after ' + propertyName)
            }
        }
        def table = new IndexedTable(columns: [[data: 'old', name: 'old']])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['columns[0][data]': 'new', 'columns[0][name]': 'new']), listener)

        then: 'the vetoed key is as it was, the other is written, and each key is announced before and after'
        table.columns == [[data: 'old', name: 'new']]
        asked == ['before data', 'after data', 'before name', 'after name']
    }

    void 'A name with two indexers writes the entries a held map takes even when it refuses one of them'() {
        given:
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        def refusing = new RefusingKeyMap(refused: 'locked', initial: [locked: 'old', free: 'old'])
        def table = new IndexedTable(columns: [refusing])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['columns[0][locked]': 'new', 'columns[0][free]': 'new']), listener)

        then: 'the key the map refuses is reported and left as it was, and the other key is written'
        refusing.getBacking() == [locked: 'old', free: 'new']
        bindingErrors*.propertyName == ['columns[0][locked]']
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A filter that has an indexer of its own does not stop the held map from being written'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable(columns: [[data: 'old', keep: 'me']])

        when:
        binder.bind(table, new SimpleMapDataBindingSource([(name): 'new']), filter, null, null)

        then:
        table.columns == expected

        where:
        name                        | filter         || expected
        'selected[0].columns[0][data]' | 'selected[0]' || [[data: 'new', keep: 'me']]
        'selected.columns[0][data]'    | 'selected'    || [[data: 'new', keep: 'me']]
        'other[0].columns[0][data]'    | 'selected[0]' || [[data: 'old', keep: 'me']]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'a nested index or key past the growth limit does not grow what the object already holds'() {
        given:
        def binder = new SimpleDataBinder(autoGrowCollectionLimit: 3)
        def table = new IndexedTable(rows: [['a']], columns: [[data: 'old']])

        when:
        binder.bind table, new SimpleMapDataBindingSource(source)

        then:
        table.rows == expectedRows
        table.columns == expectedColumns

        where:
        source                                                       || expectedRows              | expectedColumns
        ['rows[0][2]': 'in']                                         || [['a', null, 'in']]       | [[data: 'old']]
        ['rows[0][1000]': 'far']                                     || [['a']]                   | [[data: 'old']]
        ['rows[0][3]': 'at the limit']                               || [['a']]                   | [[data: 'old']]
        ['columns[0][data]': 'new']                                  || [['a']]                   | [[data: 'new']]
        ['columns[0][one]': '1', 'columns[0][two]': '2']             || [['a']]                   | [[data: 'old', one: '1', two: '2']]
        ['columns[0][one]': '1', 'columns[0][two]': '2', 'columns[0][three]': '3'] || [['a']]    | [[data: 'old', one: '1', two: '2']]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A supplied object is bound only when its indexed name is accepted by the bind'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()
        def factory = new Factory(name: 'Uno')

        when:
        String prefix = prefixed ? 'selected.' : ''
        binder.bind(table, new SimpleMapDataBindingSource([(prefix + 'factories[0]'): factory, (prefix + 'factories[0][name]'): 'new']),
                filter, null, null)

        then:
        factory.name == expected

        where:
        prefixed | filter     || expected
        true     | 'selected' || 'new'
        false    | 'selected' || 'Uno'
        false    | null       || 'new'
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A supplied object is changed only when the list or map it is named in accepts it'() {
        given:
        def binder = new SimpleDataBinder(autoGrowCollectionLimit: 3)
        def supplied = new Factory(name: 'Uno')
        def holder = new IndexedHolder(factories: heldList.collect { new Factory(name: it) }, byName: heldMap.collectEntries { k, v -> [(k): new Factory(name: v)] })

        when:
        binder.bind holder, new SimpleMapDataBindingSource([(property + '[' + index + ']'): supplied, (property + '[' + index + '][name]'): 'new'])

        then: 'a supplied object that the list attached is changed, and the element that the list already held is changed when it did not take the supplied one'
        boolean occupied = property == 'factories' && index.toInteger() < heldList.size()
        supplied.name == (accepted && !occupied ? 'new' : 'Uno')
        !(accepted && occupied) || holder.factories[index.toInteger()].name == 'new'
        !occupied || !holder.factories.contains(supplied)

        where:
        property    | index   | heldList    | heldMap                    || accepted
        'factories' | '0'     | []          | [:]                        || true
        'factories' | '2'     | []          | [:]                        || true
        'factories' | '3'     | []          | [:]                        || false
        'factories' | '1000'  | []          | [:]                        || false
        'factories' | '1'     | ['a']       | [:]                        || true
        'factories' | '2'     | ['a']       | [:]                        || true
        'factories' | '3'     | ['a']       | [:]                        || false
        'factories' | '1'     | ['a', 'b', 'c', 'd'] | [:]               || true
        'factories' | '5'     | ['a', 'b', 'c', 'd'] | [:]               || false
        'byName'    | 'x'     | []          | [:]                        || true
        'byName'    | 'x'     | []          | [a: '1', b: '2']           || true
        'byName'    | 'x'     | []          | [a: '1', b: '2', c: '3']   || false
        'byName'    | 'a'     | []          | [a: '1', b: '2', c: '3']   || true
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers does not write a BigDecimal beyond the permitted scale into a map or list the object holds'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable(columns: [[data: 'old']], rows: [['a']])
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }

        when:
        binder.bind table, new SimpleMapDataBindingSource([(name): value]), listener

        then: 'the held value stays and the value gets a binding error, as a name with one indexer does'
        table.columns == [[data: 'old']]
        table.rows == [['a']]
        bindingErrors*.propertyName == [name]
        bindingErrors[0].cause instanceof NumberFormatException

        where:
        name               | value
        'columns[0][data]' | new BigDecimal('1e1001')
        'columns[0][data]' | new BigDecimal('1e-1001')
        'rows[0][0]'       | new BigDecimal('1e1001')
        'columns[0][data]' | [nested: new BigDecimal('1e1001')]
        'columns[0][data]' | [new BigDecimal('1e-1001')]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers whose value is rejected for its scale does not stop the other entries of the element'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable(columns: [[data: 'old', keep: 'me']])
        def bindingErrors = []
        def listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }

        when:
        binder.bind table, new SimpleMapDataBindingSource(['columns[0][data]': 'new', 'columns[0][other]': new BigDecimal('1e1001')]), listener

        then:
        table.columns == [[data: 'new', keep: 'me']]
        bindingErrors*.propertyName == ['columns[0][other]']
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers writes a BigDecimal inside the permitted scale into a held map'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable(columns: [[data: 'old']])

        when:
        binder.bind table, new SimpleMapDataBindingSource(['columns[0][data]': new BigDecimal('1e1000')])

        then:
        table.columns == [[data: new BigDecimal('1e1000')]]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'The include and exclude lists and the filter decide whether a supplied object or a held map is changed'() {
        given:
        def binder = new SimpleDataBinder()
        def supplied = new Factory(name: 'Uno')
        def table = new IndexedTable(columns: [[data: 'old']])
        Map entries = [:]
        entries[prefix + 'factories[0]'] = supplied
        entries[prefix + 'factories[0][name]'] = 'new'
        entries[prefix + 'columns[0][data]'] = 'new'

        when:
        binder.bind table, new SimpleMapDataBindingSource(entries), filter, whiteList, blackList

        then:
        supplied.name == (objectChanged ? 'new' : 'Uno')
        table.columns == [[data: mapChanged ? 'new' : 'old']]

        where:
        prefix      | filter      | whiteList                 | blackList                 || objectChanged | mapChanged
        ''          | null        | null                      | null                      || true          | true
        ''          | null        | ['factories']             | null                      || true          | false
        ''          | null        | ['columns']               | null                      || false         | true
        ''          | null        | ['factories.name']        | null                      || true          | false
        ''          | null        | null                      | ['factories']             || false         | true
        ''          | null        | null                      | ['columns']               || true          | false
        ''          | null        | ['factories', 'columns']  | ['columns']               || true          | false
        'selected.' | 'selected'  | null                      | null                      || true          | true
        ''          | 'selected'  | null                      | null                      || false         | false
        'selected.' | 'selected'  | ['factories']             | null                      || true          | false
        'selected.' | 'selected'  | null                      | ['columns']               || true          | false
        'other.'    | 'selected'  | null                      | null                      || false         | false
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A supplied object under an indexed name the object has no property for is not changed'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable()
        def factory = new Factory(name: 'Uno')

        when:
        binder.bind table, new SimpleMapDataBindingSource(['missing[0]': factory, 'missing[0][name]': 'new'])

        then:
        factory.name == 'Uno'
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A name with two indexers writes into a list that the object holds at the first index'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new IndexedTable(rows: [['old']])

        when:
        binder.bind table, new SimpleMapDataBindingSource(['rows[0][0]': 'new', 'rows[0][2]': 'added'])

        then: 'the position is replaced, and a position past the end extends the list'
        table.rows == [['new', null, 'added']]
    }

    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'names with one indexer are bound as before'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()

        when:
        binder.bind widget, new SimpleMapDataBindingSource(['integers[1]': 2, 'integers[0]': 1])

        then:
        widget.integers == [1, 2]
    }

    @Issue('GRAILS-10865')
    void 'Test binding to an inherited typed collection'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new ClassWithInheritedTypedCollection()

        when:
        binder.bind obj, [list: ['1', '2', '3'], 'map[one]': '1', 'map[two]': '2' ] as SimpleMapDataBindingSource

        then:
        obj.list == [1, 2, 3]
        obj.map.one == 1
        obj.map.two == 2
    }

    @Issue('https://github.com/apache/grails-core/issues/11140')
    void 'Test bind a Integer on a List<Long>'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()

        when:
        binder.bind widget, [listOfLongs: 4] as SimpleMapDataBindingSource

        then:
        widget.listOfLongs == [4L]
        widget.listOfLongs.first().getClass() == Long
    }

    @Issue('https://github.com/apache/grails-core/issues/11235')
    void 'Test binding to a list using custom value converters'() {
        given:
        def binder = new SimpleDataBinder()
        def comment = new Comment()

        and:
        binder.registerConverter(new ValueConverter() {
            @Override
            boolean canConvert(Object value) {
                value instanceof String
            }

            @Override
            Object convert(Object value) {
                new Attachment(filename: "$value")
            }

            @Override
            Class<?> getTargetType() {
                return Attachment
            }
        })

        when:
        binder.bind comment, [
                'attachments[0]': 'foo.txt',
                'attachments[1]': 'bar.txt'
        ] as SimpleMapDataBindingSource

        then:
        comment.attachments.size() == 2
        comment.attachments.find { it.filename == 'foo.txt' }
        comment.attachments.find { it.filename == 'bar.txt' }
    }

    @Issue('https://github.com/apache/grails-core/issues/12150')
    void 'Test binding when class and embedded classes both implements an interface'() {
        given:
        SimpleDataBinder binder = new SimpleDataBinder()

        and:
        SimpleMapDataBindingSource input = [a: [data: 'abc']] as SimpleMapDataBindingSource
        ClassB classWithInterface = new ClassB()

        when:
        binder.bind(classWithInterface, input)

        then:
        classWithInterface.a.data == 'abc'
    }

    @Issue('https://github.com/apache/grails-core/issues/12150')
    void 'Test binding when class and embedded classes extends abstract class and implements an interface'() {
        given:
        SimpleDataBinder binder = new SimpleDataBinder()

        and:
        SimpleMapDataBindingSource input = [a: [data: 'abc']] as SimpleMapDataBindingSource
        FromAbstractB fromAbstractB = new FromAbstractB()

        when:
        binder.bind(fromAbstractB, input)

        then:
        fromAbstractB.a.data == 'abc'
    }

    void 'Test binding when property is static Object, it should not bind'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()

        when:
        binder.bind widget, [objectStaticProp: 6174] as SimpleMapDataBindingSource

        then:
        widget.objectStaticProp instanceof Closure
    }

    void 'Test binding when property is static, it should not bind'() {
        given:
        def binder = new SimpleDataBinder()
        def widget = new Widget()

        when:
        binder.bind widget, [stringStaticProp: 'abc'] as SimpleMapDataBindingSource

        then:
        widget.stringStaticProp == 'unchanged'
    }

    void "a BigDecimal with a scale beyond 1000 either way is not bound"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final numbers = new Numbers()

        when:
        binder.bind(numbers, new SimpleMapDataBindingSource([(property): value]), listener)

        then: 'the property is not set and gets a binding error'
        numbers[property] == null
        bindingErrors*.propertyName == [property]
        bindingErrors[0].rejectedValue == value
        bindingErrors[0].cause instanceof NumberFormatException

        where:
        property          | value
        'bigDecimalValue' | new BigDecimal('1e-1001')
        'bigDecimalValue' | new BigDecimal('1e1001')
        'bigDecimalValue' | new BigDecimal('0.' + '0' * 1000 + '1')
        'bigIntegerValue' | new BigDecimal('1e-1001')
        'bigIntegerValue' | new BigDecimal('1e1001')
        'longValue'       | new BigDecimal('1e-1001')
        'integerValue'    | new BigDecimal('1e-1001')
        'doubleValue'     | new BigDecimal('1e-1001')
        'stringValue'     | new BigDecimal('1e-1001')
        'objectValue'     | new BigDecimal('1e-1001')
        'bigDecimals'     | [new BigDecimal('1.5'), new BigDecimal('1e-1001')]
        'integers'        | [1, new BigDecimal('1e-1001')]
        'bigDecimalArray' | [new BigDecimal('1.5'), new BigDecimal('1e-1001')] as BigDecimal[]
        'bigDecimalMap'   | [low: new BigDecimal('1.5'), high: new BigDecimal('1e1001')]
        'nested'          | [name: 'n', amount: new BigDecimal('1e-1001')]
        'nestedAmounts'   | [[name: 'n', amount: new BigDecimal('1.5')], [name: 'm', amount: new BigDecimal('1e-1001')]]
        'objectValue'     | [[new BigDecimal('1.5')], [new BigDecimal('1e-1001')]]
        'objectValue'     | [a: [b: [new BigDecimal('1.5'), new BigDecimal('1e1001')]]]
        'objectValue'     | [[new BigDecimal('1e-1001')] as Object[]]
        'objectValue'     | [[new BigDecimal('1e-1001')]] as Object[]
    }

    void "a BigDecimal with a scale of up to 1000 either way is bound as before"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final numbers = new Numbers()

        when:
        binder.bind(numbers, new SimpleMapDataBindingSource([(property): value]), listener)

        then:
        bindingErrors.empty
        numbers[property] == expected

        where:
        property          | value                             | expected
        'bigDecimalValue' | new BigDecimal('1e-1000')         | new BigDecimal('1e-1000')
        'bigDecimalValue' | new BigDecimal('1e1000')          | new BigDecimal('1e1000')
        'bigDecimalValue' | new BigDecimal('12.5')            | new BigDecimal('12.5')
        'doubleValue'     | new BigDecimal('1e-1000')         | 0.0d
        'bigDecimals'     | [new BigDecimal('1e-1000')]       | [new BigDecimal('1e-1000')]
        'objectValue'     | [[a: [new BigDecimal('1e1000')]]] | [[a: [new BigDecimal('1e1000')]]]
    }

    void "a value that holds itself is looked into once"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final inRange = [amount: new BigDecimal('1.5')]
        inRange.self = inRange
        inRange.list = [inRange, new BigDecimal('2.5')]
        final beyond = [name: 'n']
        beyond.list = [beyond, [amount: new BigDecimal('1e-1001')]]
        final numbers = new Numbers()

        when:
        binder.bind(numbers, new SimpleMapDataBindingSource([objectValue: inRange, nested: beyond]), listener)

        then: 'the value in range is bound and the other gets a binding error'
        bindingErrors*.propertyName == ['nested']
        numbers.nested == null
        numbers.objectValue.is(inRange)
    }

    void "the binding of a nested object does not look into its part of the value again"() {
        given: 'three levels of nested objects, the innermost holding a map that counts how often it is looked into'
        final binder = new SimpleDataBinder()
        final extra = new KeyCountingMap()
        extra.amount = new BigDecimal('1.5')
        final source = [name: 'outer', children: [[name: 'middle', children: [[name: 'inner', extra: extra]]]]]
        final tree = new TreeNode()

        when:
        binder.bind(tree, new SimpleMapDataBindingSource(source))

        then:
        tree.children[0].children[0].extra.is(extra)
        extra.keySetCalls() == 1
    }

    void "a value is looked into again when it is bound again"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final amounts = [new BigDecimal('1.5')]
        binder.bind(new Numbers(), new SimpleMapDataBindingSource([objectValue: amounts]), listener)
        amounts << new BigDecimal('1e-1001')
        final numbers = new Numbers()

        when:
        binder.bind(numbers, new SimpleMapDataBindingSource([objectValue: amounts]), listener)

        then:
        bindingErrors*.propertyName == ['objectValue']
        numbers.objectValue == null
    }

    void "an indexed property is not bound to a BigDecimal with a scale beyond 1000 either way"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final numbers = new Numbers()

        when:
        binder.bind(numbers, new SimpleMapDataBindingSource(['bigDecimals[0]': new BigDecimal('1.5'), 'bigDecimals[1]': new BigDecimal('1e-1001')]), listener)

        then: 'the element in range is bound and the other gets a binding error'
        numbers.bigDecimals == [new BigDecimal('1.5')]
        bindingErrors*.propertyName == ['bigDecimals[1]']
    }

    void "a BigDecimal with a scale beyond 1000 either way that a listener puts into a nested list in place is not converted"() {
        given: 'a listener that turns the texts of a nested list into numbers in place, after the binder has looked into the list'
        final conversionService = Mock(ConversionService)
        final binder = new SimpleDataBinder(conversionService: conversionService)
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object obj, String propertyName, Object value, Object errors) {
                if (propertyName == 'nested') {
                    ((List) ((Map) value).counts).replaceAll { new BigDecimal(it.toString()) }
                }
                true
            }

            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final numbers = new Numbers()

        when:
        binder.bind(numbers, new SimpleMapDataBindingSource([nested: [name: 'n', counts: [text]]]), listener)

        then: 'the nested list gets a binding error before the conversion service is asked'
        0 * conversionService._
        numbers.nested.name == 'n'
        !numbers.nested.counts
        bindingErrors*.propertyName == ['counts']
        bindingErrors[0].cause instanceof NumberFormatException

        where:
        text << ['1e-1001', '1e1001']
    }

    void "a BigDecimal with a scale of up to 1000 either way that a listener puts into a nested list in place is converted as before"() {
        given:
        final conversionService = Mock(ConversionService)
        final binder = new SimpleDataBinder(conversionService: conversionService)
        final listener = new DataBindingListenerAdapter() {
            Boolean beforeBinding(Object obj, String propertyName, Object value, Object errors) {
                if (propertyName == 'nested') {
                    ((List) ((Map) value).counts).replaceAll { new BigDecimal(it.toString()) }
                }
                true
            }
        }
        final numbers = new Numbers()

        when:
        binder.bind(numbers, new SimpleMapDataBindingSource([nested: [name: 'n', counts: [text]]]), listener)

        then:
        1 * conversionService.canConvert(BigDecimal, Integer) >> true
        1 * conversionService.convert(new BigDecimal(text), Integer) >> count
        numbers.nested.counts == [count]

        where:
        text      | count
        '5'       | 5
        '1e-1000' | 0
    }

    private static final List<List> LIST_INDEXES = [
        ['0', 'bound', 0], ['7', 'bound', 7], ['007', 'bound', 7], ['255', 'bound', 255], ['0' * 3000 + '5', 'bound', 5],
        ['256', 'skipped', null], ['2147483647', 'skipped', null],
        ['2147483648', 'rejected', null], ['4294967296', 'rejected', null], ['9223372036854775807', 'rejected', null],
        ['9223372036854775808', 'rejected', null], ['9' * 30, 'rejected', null], ['9' * 3000, 'rejected', null],
        ['-1', 'rejected', null], ['abc', 'rejected', null], ['', 'rejected', null], ['1.5', 'rejected', null],
    ]

    @Unroll
    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'The index of a name with two indexers in a list is #kind for a text of #size characters, with a listener #withListener'() {
        given:
        IndexedTable table = new IndexedTable()
        List<String> rejected = []
        DataBindingListener listener = withListener ? new DataBindingListenerAdapter() {
            void bindingError(BindingError error, Object errors) {
                rejected << error.propertyName
            }
        } : null
        String name = "columns[${index}][data]".toString()
        Map<String, Object> source = new LinkedHashMap<String, Object>()
        source.put('columns[0][keep]', 'yes')
        source.put(name, 'v')

        when:
        if (withListener) {
            new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(source), listener)
        } else {
            new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(source))
        }

        then: 'the bind goes on, so the other fields are bound whatever the index'
        noExceptionThrown()
        table.columns[0].keep == 'yes'

        and: 'a position is bound, a position past the growth limit is left out as it always was, and any other text is a binding error that names the parameter'
        kind == 'bound' ? table.columns[position].data == 'v' : table.columns.every { it?.data != 'v' }
        kind == 'bound' || table.columns.size() == 1
        rejected == (withListener && kind == 'rejected' ? [name] : [])

        where:
        [index, kind, position, withListener] << LIST_INDEXES.collectMany { List row -> [true, false].collect { Boolean listenerOn -> row + [listenerOn] } }
        size = index.size()
    }

    @Unroll
    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'The spellings #first and #second of one position in a list are one element, whichever comes first'() {
        given:
        IndexedTable table = new IndexedTable()
        Map<String, Object> source = new LinkedHashMap<String, Object>()
        (swapped ? [[second, 'other', 'b'], [first, 'data', 'a']] : [[first, 'data', 'a'], [second, 'other', 'b']]).each { List part ->
            source.put("columns[${part[0]}][${part[1]}]".toString(), part[2])
        }

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(source))

        then:
        table.columns[1] == [data: 'a', other: 'b']
        table.columns.size() == 2

        where:
        [first, second, swapped] << [['1', '01'], ['1', '001'], ['01', '001'], ['1', '0001'], ['01', '1']].collectMany { List pair -> [false, true].collect { Boolean flip -> pair + [flip] } }
    }

    @Unroll
    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'The spellings #first and #second of a key in a map are two entries'() {
        given:
        IndexedTable table = new IndexedTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource([("cells[${first}][data]".toString()): 'a', ("cells[${second}][other]".toString()): 'b']))

        then:
        table.cells[first] == [data: 'a']
        table.cells[second] == [other: 'b']

        where:
        [first, second] << [['1', '01'], ['1', '001'], ['01', '001']]
    }

    private static final Map<String, Class> DECLARED_MAPS = [
        'Map': MapOfMaps, 'LinkedHashMap': MapOfLinkedHashMaps, 'HashMap': MapOfHashMaps, 'TreeMap': MapOfTreeMaps, 'Hashtable': MapOfHashtables,
    ]

    @Unroll
    @Issue('https://github.com/apache/grails-core/issues/15064')
    void 'A map declared with #declared elements stores an element of that type, given #given'() {
        given:
        Class holderType = DECLARED_MAPS[declared]
        def holder = holderType.getDeclaredConstructor().newInstance()
        Class elementType = holderType.getDeclaredField('values').genericType.actualTypeArguments[1].with { it instanceof Class ? it : it.rawType }
        Class ownType = elementType.isInterface() ? LinkedHashMap : elementType
        Map source = given == 'a map of its own type' ? ['values[a]': ownType.getDeclaredConstructor().newInstance().with { it.putAll([x: '1']); it }] :
                given == 'another kind of map' ? ['values[a]': new LinkedHashMap([x: '1'])] : ['values[a][x]': '1']

        when:
        new SimpleDataBinder().bind(holder, new SimpleMapDataBindingSource(source))

        then: 'an element is stored as the declared type; a name with two indexers is built into a map type that a LinkedHashMap is, and is left out, as the guide says, for a map type that it is not'
        if (given == 'a name with two indexers' && declared in ['TreeMap', 'Hashtable']) {
            assert holder.values == null
        } else {
            assert elementType.isInstance(holder.values.a)
            assert holder.values.a.x == '1'
        }

        where:
        [declared, given] << [DECLARED_MAPS.keySet().toList(), ['a map of its own type', 'another kind of map', 'a name with two indexers']].combinations()
    }
}

class Numbers {
    BigDecimal bigDecimalValue
    BigInteger bigIntegerValue
    Long longValue
    Integer integerValue
    Double doubleValue
    String stringValue
    Object objectValue
    List<BigDecimal> bigDecimals
    List<Integer> integers
    BigDecimal[] bigDecimalArray
    Map<String, BigDecimal> bigDecimalMap
    NestedAmount nested
    List<NestedAmount> nestedAmounts
}

class TreeNode {
    String name
    List<TreeNode> children
    Object extra
}

class KeyCountingMap extends LinkedHashMap<String, Object> {

    private int keySetCalls

    @Override
    Set<String> keySet() {
        keySetCalls++
        super.keySet()
    }

    int keySetCalls() {
        keySetCalls
    }
}

class NestedAmount {
    String name
    BigDecimal amount
    List<Integer> counts
}

class Factory {
    def name
    List<Widget> widgets
    boolean isActive
}

class Widget {
    def alpha
    def beta
    Integer delta
    Number epsilon
    Set<String> widgetChildren
    Gadget nestedGadget
    Set<Integer> numbers
    Range validNumbers = 4..42
    byte[] byteArray
    Integer[] integers
    List<String> names
    @BindUsing({ obj, source ->
        def cnt = source['listOfIntegers'] as int
        def result = []
        cnt.times { result << it }
        result
    })
    List<Integer> listOfIntegers = []
    List<Long> listOfLongs = []
    Set<Factory> factories
    static objectStaticProp = { -> 495 }
    static String stringStaticProp = 'unchanged'
}

class Gadget extends Widget {
    def gamma
}

class Fidget {
    def name
    Gadget gadget
}

class DateContainer {
    LocalDateTime localDateTime
    Date utilDate
    java.sql.Date sqlDate
    Calendar calendar

    @BindingFormat('MMddyyyy')
    Date formattedUtilDate
}

enum Role {
    ADMIN, USER
}

class SystemUser {
    Role role
}

abstract class AbstractClassWithTypedCollection {
    List<Integer> list
    Map<String, Integer> map
}

class ClassWithInheritedTypedCollection extends AbstractClassWithTypedCollection {}

class DateCollection {
    List<Date> dates

}

class IndexedHolder {
    List<Factory> factories
    Map<String, Factory> byName
}

class MapOfMaps {
    Map<String, Map> values
}

class MapOfLinkedHashMaps {
    Map<String, LinkedHashMap> values
}

class MapOfHashMaps {
    Map<String, HashMap> values
}

class MapOfTreeMaps {
    Map<String, TreeMap> values
}

class MapOfHashtables {
    Map<String, Hashtable> values
}

class NullCloneMap extends HashMap implements Cloneable {
    Object clone() {
        null
    }
}

class SharingMap extends HashMap implements Cloneable {
    Object clone() {
        this
    }
}

class IndexedTable {
    String other
    List<Map> columns
    Map<String, Map> cells
    SortedMap<String, Map> sortedCells
    List<Factory> factories
    List<List> rows
}

class RecordingBinder extends SimpleDataBinder {
    List<Boolean> seenDataSourceAware = []

    @Override
    protected processIndexedProperty(obj, MetaProperty metaProperty, IndexedPropertyReferenceDescriptor descriptor, val, DataBindingSource source, DataBindingListener listener, errors) {
        seenDataSourceAware << source.dataSourceAware
        super.processIndexedProperty(obj, metaProperty, descriptor, val, source, listener, errors)
    }
}

class Comment {
    Set<Attachment> attachments
}

class Attachment {
    String filename
}

interface InterfaceA {
    String getData()
}

interface InterfaceB {
    InterfaceA getA()
}

class ClassA implements InterfaceA {
    String data
}

class ClassB implements InterfaceB {
    ClassA a
}

class AbstractB {
    ClassA a
}

class FromAbstractB extends AbstractB {

}

/** A map that refuses to put one key, as a map that guards some of its entries does. */
class RefusingKeyMap extends AbstractMap<String, Object> {
    String refused
    Map<String, Object> backing = new LinkedHashMap<String, Object>()

    void setInitial(Map<String, Object> initial) {
        backing.putAll(initial)
    }

    @Override
    Object put(String key, Object value) {
        if (key == refused) {
            throw new UnsupportedOperationException("The key ${key} is read only")
        }
        backing.put(key, value)
    }

    @Override
    Set<Map.Entry<String, Object>> entrySet() {
        backing.entrySet()
    }
}
