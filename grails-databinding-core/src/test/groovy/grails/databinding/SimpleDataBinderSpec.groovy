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
import grails.databinding.events.DataBindingListenerAdapter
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

        when: 'a time in UTC, read in UTC'
        obj.utilDate = null
        binder.bind obj, new SimpleMapDataBindingSource([utilDate: "2011-03-12T09:24:22Z"])
        calendar.setTimeZone(TimeZone.getTimeZone('UTC'))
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

    void 'Test binding an indexed typed map with a Map-constructor-only value type'() {
        given:
        def binder = new SimpleDataBinder()
        def target = new MapConstructorValueHolder()

        when:
        binder.bind(target, ['values[one]': [name: 'First']] as SimpleMapDataBindingSource)

        then:
        target.values.one.name == 'First'
    }

    void 'Test binding an indexed typed map entry whose key names a bean property of the map'() {
        given:
        def binder = new SimpleDataBinder()
        def target = new MapConstructorValueHolder()

        when:
        binder.bind(target, ['values[properties]': [name: 'First'], 'values[metaClass]': [name: 'Second']] as SimpleMapDataBindingSource)

        then:
        target.values.get('properties').name == 'First'
        target.values.get('metaClass').name == 'Second'
        target.values.size() == 2
    }

    void 'Test an empty whiteList binds no properties'() {
        given:
        def binder = new SimpleDataBinder()
        def target = new MapConstructorValue(name: 'Original')

        when:
        binder.bind(target, [name: 'Changed'] as SimpleMapDataBindingSource, [])

        then:
        target.name == 'Original'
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

    @Unroll
    void 'a name with two indexers binds the entry of the element that #held holds'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new MultipleIndexersTable()
        held.call(table)

        when:
        binder.bind(table, new SimpleMapDataBindingSource(['items[0][data]': 'new', 'items[0][other]': 'y']))

        then:
        table.items.size() == 1
        table.items[0].data == 'new'
        table.items[0].other == 'y'

        where:
        held << [
                { MultipleIndexersTable t -> },
                { MultipleIndexersTable t -> t.items = [new MultipleIndexersItem(data: 'old', other: 'x')] },
        ]
    }

    @Unroll
    void 'a name with two indexers puts its entries in a map under the first index: #names'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new MultipleIndexersTable()

        when:
        binder.bind(table, new SimpleMapDataBindingSource(names))

        then:
        table.columns == [[data: 'id', name: 'Id']]

        where:
        names << [
                ['columns[0][data]': 'id', 'columns[0][name]': 'Id'],
                ['columns[0]["data"]': 'id', "columns[0]['name']": 'Id'],
                ['columns[ 0 ][data]': 'id', 'columns[0][name]': 'Id'],
                ['columns[0]': [data: 'id'], 'columns[0][name]': 'Id'],
        ]
    }

    @Unroll
    void 'a name with two indexers on #type is ignored as before, does not throw and does not stop the names beside it'() {
        given:
        def table = new MultipleIndexersTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(names + ['columns[0][data]': 'ok']))

        then:
        noExceptionThrown()
        table."$property" == null || table."$property".isEmpty()
        table.columns == [[data: 'ok']]

        where:
        type                    | property      | names
        'List<List<String>>'    | 'grid'        | ['grid[0][1]': 'v']
        'List<List>'            | 'rows'        | ['rows[0][1]': 'v']
        'List<String>'          | 'tags'        | ['tags[0][x]': 'v']
        'Map<String, String>'   | 'labels'      | ['labels[a][b]': 'v']
        'Map<String, Map>'      | 'mapOfMaps'   | ['mapOfMaps[a][data]': 'x']
        'Map<String, Map>'      | 'mapOfMaps'   | ["mapOfMaps['a'][data]": 'x']
        'Map<String, Object>'   | 'mapOfObjects'| ['mapOfObjects[a][data]': 'x']
        'Map<String, List>'     | 'mapOfLists'  | ['mapOfLists[a][data]': 'x']
        'Map<String, bean>'     | 'cells'       | ['cells[a][data]': 'x']
        'Map<String, bean>'     | 'cells'       | ["cells['k'][data]": 'x']
        'Map<String, bean>'     | 'cells'       | ['cells[a][bogus]': 'x']
        'a raw Map'             | 'raw'         | ['raw[a][b]': '1']
        'a SortedSet'           | 'sorted'      | ['sorted[0][data]': 'x']
        'a bean without a public constructor' | 'hidden' | ['hidden[0][name]': 'x']
        'a bean and an entry it has no property for' | 'items' | ['items[0][bogus]': 'x']
        'a bean and an empty entry' | 'items' | ['items[0][]': 'x']
        'a bean and a position after the end' | 'items' | ['items[3][bogus]': 'x']
        'List<BigDecimal>'      | 'amounts'     | ['amounts[0][x]': '1']
        'List of an enum'       | 'days'        | ['days[0][x]': 'ADMIN']
    }

    @Unroll
    void 'a name with two indexers on an array leaves the elements it holds as they are: #property'() {
        given:
        def table = new MultipleIndexersTable(strs: ['a', 'b'] as String[], ints: [1, 2] as Integer[])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource([(name): '9', 'columns[0][data]': 'ok']))

        then:
        noExceptionThrown()
        table."$property" as List == expected
        table.columns == [[data: 'ok']]

        where:
        property | name         | expected
        'strs'   | 'strs[0][1]' | ['a', 'b']
        'ints'   | 'ints[0][1]' | [1, 2]
    }

    @Unroll
    void 'a position that is not a whole number from 0 is ignored and leaves the elements as they are: #name'() {
        given:
        def table = new MultipleIndexersTable(items: [new MultipleIndexersItem(data: 'e0'), new MultipleIndexersItem(data: 'e1')])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource([(name): 'new', 'columns[0][data]': 'ok']))

        then:
        noExceptionThrown()
        table.items*.data == ['e0', 'e1']
        table.items*.other == [null, null]
        table.columns == [[data: 'ok']]

        where:
        name << ['items[][other]', 'items[abc][other]', 'items[2147483648][other]', 'items[-1][other]', 'items[1.5][other]', 'items[ ][other]']
    }

    void 'a name with two indexers on a property that the object does not have, or that is untyped, is ignored beside the names that bind'() {
        given:
        def table = new MultipleIndexersTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['missing[0][x]': 'v', 'untyped[0][x]': 'v', 'columns[0][data]': 'ok']))

        then:
        noExceptionThrown()
        table.untyped == null
        table.columns == [[data: 'ok']]
    }

    void 'a filter keeps the grouping to the names that start with it, and the name keeps the filter in front of the first index'() {
        given:
        def table = new MultipleIndexersTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['person.columns[0][data]': 'in', 'person.columns[0][name]': 'Id', 'columns[0][data]': 'outside']), 'person', null, null)

        then:
        table.columns == [[data: 'in', name: 'Id']]
    }

    @Unroll
    void 'the include list #whiteList and the exclude list #blackList decide on the property of a name with two indexers, not on its second index'() {
        given:
        def table = new MultipleIndexersTable()

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['columns[0][data]': 'ok']), whiteList, blackList)

        then:
        table.columns == expected

        where:
        whiteList     | blackList     | expected
        null          | null          | [[data: 'ok']]
        ['columns']   | null          | [[data: 'ok']]
        ['tags']      | null          | null
        null          | ['columns']   | null
        null          | ['tags']      | [[data: 'ok']]
        ['columns']   | ['columns']   | null
    }

    void 'a valid position is grouped beside the positions and the entries that are ignored'() {
        given:
        def table = new MultipleIndexersTable(items: [new MultipleIndexersItem(data: 'e0')])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['items[0][other]': 'x', 'items[abc][other]': 'y', 'items[0][bogus]': 'z', "cells['k'][data]": 'w']))

        then:
        table.items*.data == ['e0']
        table.items*.other == ['x']
        table.cells == null
    }

    void 'a map that holds an element keeps it when a name with two indexers names that key'() {
        given:
        def table = new MultipleIndexersTable(cells: [a: new MultipleIndexersItem(data: 'x', other: 'y')])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['cells[a][data]': 'new', 'columns[0][data]': 'ok']))

        then:
        table.cells.a.data == 'x'
        table.cells.a.other == 'y'
        table.columns == [[data: 'ok']]
    }

    void 'an element that the source supplies as null keeps the names with two indexers, as does a value that is not a map'() {
        given:
        def table = new MultipleIndexersTable(items: [new MultipleIndexersItem(data: 'e')])

        when:
        new SimpleDataBinder().bind(table, new SimpleMapDataBindingSource(['items[0]': null, 'items[0][other]': 'y']))

        then:
        table.items == [null]
    }

    void 'an element that the source supplies as something other than a map keeps the names with two indexers as they are'() {
        given:
        def binder = new SimpleDataBinder()
        def table = new MultipleIndexersTable()
        def dotted = new MultipleIndexersTable()
        def source = ['items[0]': new MultipleIndexersItem(data: 'supplied'), 'items[0][other]': 'y']

        when:
        binder.bind(table, new SimpleMapDataBindingSource(source))
        binder.bind(dotted, new SimpleMapDataBindingSource(['items[0]': new MultipleIndexersItem(data: 'supplied'), 'items[0].other': 'y']))

        then:
        table.items*.data == dotted.items*.data
        table.items*.other == dotted.items*.other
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

class MapConstructorValueHolder {
    Map<String, MapConstructorValue> values
}

class MapConstructorValue {
    String name

    MapConstructorValue(Map values) {
        name = values.name
    }
}

class DateCollection {
    List<Date> dates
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

class MultipleIndexersTable {
    List<Map> columns
    Map<String, MultipleIndexersItem> cells
    List<MultipleIndexersItem> items
    List<List<String>> grid
    List<String> tags
    Map<String, String> labels
    List<List> rows
    Map<String, Map> mapOfMaps
    Map<String, Object> mapOfObjects
    Map<String, List> mapOfLists
    List<BigDecimal> amounts
    List<Role> days
    String[] strs
    Integer[] ints
    Map raw
    def untyped
    SortedSet sorted
    List<MultipleIndexersPrivate> hidden
}

class MultipleIndexersPrivate {
    String name

    private MultipleIndexersPrivate() { }
}

class MultipleIndexersItem {
    String data
    String other
}
