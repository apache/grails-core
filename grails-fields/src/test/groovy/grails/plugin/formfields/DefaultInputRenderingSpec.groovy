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
package grails.plugin.formfields

import grails.gorm.validation.DefaultConstrainedProperty
import grails.plugin.formfields.mock.Employee
import grails.plugin.formfields.mock.Gender
import grails.plugin.formfields.mock.Person
import grails.plugin.formfields.taglib.AbstractFormFieldsTagLibSpec
import grails.testing.web.taglib.TagLibUnitTest
import grails.util.Environment
import grails.validation.Validateable
import grails.web.databinding.DataBindingUtils
import org.grails.datastore.gorm.validation.constraints.ScaleConstraint
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.ManyToMany
import org.grails.datastore.mapping.model.types.ManyToOne
import org.grails.datastore.mapping.model.types.OneToMany
import org.grails.datastore.mapping.model.types.OneToOne
import org.grails.scaffolding.model.property.Constrained
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Unroll
import org.springframework.web.servlet.LocaleResolver
import org.springframework.web.servlet.i18n.FixedLocaleResolver

import java.sql.Blob
import java.util.regex.Pattern
import java.time.LocalDate
import java.time.LocalDateTime

@Unroll
class DefaultInputRenderingSpec extends AbstractFormFieldsTagLibSpec  implements TagLibUnitTest<FormFieldsTagLib> {

	@Shared def basicProperty = Mock(Association)
	@Shared def oneToOneProperty
	@Shared def manyToOneProperty
	@Shared def manyToManyProperty
	@Shared def oneToManyProperty
	@Shared List<Person> people
	@Shared
	def factory
	@Shared
	def constraintRegistry

	def setupSpec() {
		people = ["Bart Simpson", "Homer Simpson", "Monty Burns"].collect {
			new Person(name: it, gender: Gender.Male, password: "password")
		}
		mockDomain(Person)
		oneToOneProperty = Mock(OneToOne) {
			getName() >> "books"
			getType() >> Person
			//getOwner() >> Person.gormPersistentEntity
			getAssociatedEntity() >> Person.gormPersistentEntity
		}
		manyToOneProperty = Mock(ManyToOne) {
			getName() >> "book"
			getType() >> Person
			//getOwner() >> Person.gormPersistentEntity
			getAssociatedEntity() >> Person.gormPersistentEntity
		}
		manyToManyProperty = Mock(ManyToMany) {
			getName() >> "books"
			getType() >> Person
			//getOwner() >> Person.gormPersistentEntity
			getAssociatedEntity() >> Person.gormPersistentEntity
		}
		oneToManyProperty = Mock(OneToMany) {
			getName() >> "books"
			getType() >> Person
			//getOwner() >> Person.gormPersistentEntity
			getAssociatedEntity() >> Person.gormPersistentEntity
		}
		factory = applicationContext.getBean(BeanPropertyAccessorFactory)
		constraintRegistry = applicationContext.getBean(DefaultConstraintRegistry)
	}

	def setup() {
		people*.save(flush: true)
		// The tag library outlives a feature: undo what a feature changes on it, the setting and a fixed locale
		tagLib.localizeNumbers = true
		tagLib.localeResolver = applicationContext.getBean('localeResolver', LocaleResolver)
		tagLib.formFieldsTemplateService = null
	}

	Constrained buildConstraints(Map map, Class propertyType = String, Class owner = Object) {
		def cp = new DefaultConstrainedProperty(owner, "prop", propertyType, constraintRegistry)
		map.entrySet().each { Map.Entry entry ->
			if (entry.key == 'scale') {
				if (!cp.hasAppliedConstraint('scale')) {
					cp.applyConstraint('scale', entry.value)
				} else {
					((ScaleConstraint) cp.getAppliedConstraint('scale')).scale = entry.value
				}
			} else {
				cp."${entry.key}" = entry.value
			}
		}
		new Constrained(cp)
	}

    private List<Person> getSimpsons() { people.findAll { it.name.contains("Simpson")} }

	def "input for a #type.simpleName property matches '#outputPattern'"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		type    | outputPattern
		String  | /input type="text"/
		Boolean | /input type="checkbox"/
		boolean | /input type="checkbox"/
		int     | /input type="number"(?![^>]*step=)/
		Integer | /input type="number"(?![^>]*step=)/
		BigDecimal | /input type="number"[^>]*step="any"/
		Double | /input type="number"[^>]*step="any"/
		Float | /input type="number"[^>]*step="any"/
		float | /input type="number"[^>]*step="any"/
		double | /input type="number"[^>]*step="any"/
		URL     | /input type="url"/
		Byte[]  | /input type="file"/
		byte[]  | /input type="file"/
		Blob    | /input type="file"/
	}

	def "input value for a #type.simpleName property matches '#outputPattern'"() {
		given:
		def model = [type: type, property: "salary", value: 10000, constraints: null, persistentProperty: basicProperty]
		def object = new Employee(salary: 10000)
		BeanPropertyAccessor accessor = factory.accessorFor(object, "salary")

		expect:
		tagLib.renderDefaultInput(accessor, model) =~ outputPattern

		where:
		type       | outputPattern
		int        | /value="10000"/
		Integer    | /value="10000"/
		BigDecimal | /value="10000"/
		Double     | /value="10000"/
		Float      | /value="10000"/
		float      | /value="10000"/
		double     | /value="10000"/
	}

	def "input value for a #type.simpleName property matches '#outputPattern' without localizing numbers"() {
		given:
		def model = [type: type, property: "salary", value: 10000, constraints: null, persistentProperty: basicProperty]
		def object = new Employee(salary: 10000)
		BeanPropertyAccessor accessor = factory.accessorFor(object, "salary")

		and:
		tagLib.localizeNumbers = false

		expect:
		tagLib.renderDefaultInput(accessor, model) =~ outputPattern

		where:
		type       | outputPattern
		int        | /value="10000"/
		Integer    | /value="10000"/
		BigDecimal | /value="10000"/
		Double     | /value="10000"/
		Float      | /value="10000"/
		float      | /value="10000"/
		double     | /value="10000"/
	}

	def "input for a #type.simpleName property with a value of '#value' matches '#outputPattern'"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty, value: value]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		type    | value                | outputPattern
		String  | "catflap"            | /value="catflap"/
		Boolean | Boolean.TRUE         | /checked="checked"/
		boolean | true                 | /checked="checked"/
		int     | 1337                 | /value="1337"/
		Integer | new Integer(1337)    | /value="1337"/
		URL     | "http://grails.apache.org/" | /value="http:\/\/grails.apache.org\/"/
	}

	@Issue('https://github.com/grails/fields/issues/60')
	void "input for a property with a password constraint does not include the value"() {
		given:
		def cp = new DefaultConstrainedProperty(Object, "prop", String, constraintRegistry)
		cp.password = true
		def c = new Constrained(cp)
		def model = [type: String, property: "prop", constraints: c, persistentProperty: basicProperty, value: 'correct horse battery staple']

		expect:
		tagLib.renderDefaultInput(model).contains('value=""')
	}

	def "input for a #{required ? 'a required' : 'an optional'} property #{required ? 'has' : 'does not have'} the required attribute"() {
		given:
		def model = [type: String, property: "prop", required: required, constraints: null, persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model).contains('required=""') ^ !required

		where:
		required << [true, false]
	}

	def "input for #{invalid ? 'an invalid' : 'a valid'} property #{invalid ? 'has' : 'does not have'} the invalid attribute"() {
		given:
		def model = [type: String, property: "prop", invalid: invalid, constraints: null, persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model).contains('invalid=""') ^ !invalid

		where:
		invalid << [true, false]
	}

	def "input for an enum property is a select"() {
		given:
		def model = [type: Environment, property: "prop", constraints: null, persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /select name="prop"/
		Environment.values().every {
			output =~ /option value="$it"/
		}
	}

	def "enum select has correct selected option"() {
		given:
		def model = [type: Environment, property: "prop", constraints: null, persistentProperty: basicProperty, value: Environment.PRODUCTION]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /<option value="PRODUCTION" selected="selected"/
	}

	def "input for a #type.simpleName property is a special select type"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		type          | outputPattern
		Date          | /select name="prop_day"/
		Calendar      | /select name="prop_day"/
		java.sql.Date | /select name="prop_day"/
		java.sql.Time | /select name="prop_day"/
		LocalDate     | /select name="prop_day"/
		LocalDateTime | /select name="prop_day"/
		TimeZone      | /<option value="Europe\/London"/
		Locale        | /<option value="en_GB"/
		Currency      | /<option value="GBP"/
	}

	def "input for a #type.simpleName property has the correct option(s) selected"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty, value: value]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		type          | value                                 | outputPattern
		Date          | new Date(108, 9, 2)                   | /option value="2008" selected="selected"/
		Calendar      | new GregorianCalendar(2008, 9, 2)     | /option value="2008" selected="selected"/
		java.sql.Date | new java.sql.Date(108, 9, 2)          | /option value="2008" selected="selected"/
		LocalDate     | LocalDate.of(2008, 9, 2)              | /option value="2008" selected="selected"/
		LocalDateTime | LocalDateTime.of(2008, 9, 2, 0, 0)    | /option value="2008" selected="selected"/
		java.sql.Time | new java.sql.Time(13, 29, 1)          | /option value="13" selected="selected"/
		TimeZone      | TimeZone.getTimeZone("Europe/London") | /<option value="Europe\/London" selected="selected"/
		Locale        | Locale.ITALIAN                        | /<option value="it" selected="selected"/
		Currency      | Currency.getInstance("USD")           | /<option value="USD" selected="selected"/
	}

	def "select with Date types for #{required ? 'a required' : 'an optional'} #type.simpleName property #{required ? 'does not have' : 'has'} a no-selection option"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty, required: required]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output.contains('<option value=""') ^ required

		where:
		type          | required
		Date          | true
		Calendar      | true
		java.sql.Date | true
		java.sql.Time | true
		LocalDate     | true
		LocalDateTime | true
		Date          | false
		Calendar      | false
		java.sql.Date | false
		java.sql.Time | false
		LocalDate     | false
		LocalDateTime | false
	}

	def "select for a #type.simpleName property has a precision of 'day'"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output.contains('select name="prop_year"')
		output.contains('select name="prop_month"')
		output.contains('select name="prop_day"')
		!output.contains('select name="prop_hour"')
		!output.contains('select name="prop_minute"')

		where:
		type << [Date, Calendar, java.sql.Date, LocalDate]
	}

	def "select for a Time property has a precision of 'minute'"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output.contains('select name="prop_year"')
		output.contains('select name="prop_month"')
		output.contains('select name="prop_day"')
		output.contains('select name="prop_hour"')
		output.contains('select name="prop_minute"')

		where:
		type << [java.sql.Time, LocalDateTime]
	}

	def "select with Locale,TZ,currency for #{required ? 'a required' : 'an optional'} #type.simpleName property #{required ? 'does not have' : 'has'} a no-selection option"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: basicProperty, required: required]

		expect:
		tagLib.renderDefaultInput(model).contains('<option value=""></option>') ^ required

		where:
		type     | required
		TimeZone | true
		Locale   | true
		Currency | true
		TimeZone | false
		Locale   | false
		Currency | false
	}

	def "input for a String property with #constraints constraints matches #outputPattern"() {
		given:
		def model = [type: String, property: "prop", constraints: buildConstraints(constraints), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		constraints      | outputPattern
		[email: true]    | /type="email"/
		[url: true]      | /type="url"/
		[password: true] | /type="password"/
	}

	def "input for a numeric property with a range constraint is a range"() {
		given:
		def model = [type: Integer, property: "prop", constraints: buildConstraints([range: (0..10)]), persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /input type="range"/
		output =~ /min="0"/
		output =~ /max="10"/
	}

	def "the range input for a #type.simpleName property with #constraints constraints has the step #outputPattern"() {
		given:
		def model = [type: type, property: "prop", constraints: buildConstraints(constraints, type), persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /input type="range"/
		output =~ outputPattern

		where:
		type       | constraints                               || outputPattern
		Integer    | [range: (0..10)]                          || /input type="range"(?![^>]*step=)/
		Double     | [range: (0d..1d)]                         || /step="any"/
		BigDecimal | [range: (0.0G..1.0G)]                     || /step="any"/
		BigDecimal | [range: (0.0G..1.0G), scale: 0]           || /step="1"/
		BigDecimal | [range: (0.0G..1.0G), scale: 2]           || /step="0.01"/
		BigDecimal | [range: (0.005G..1.0G), scale: 2]         || /step="any"/
		BigDecimal | [range: (0.0G..1.0G), scale: 15]          || /step="0.${'0' * 14}1"/
		BigDecimal | [range: (0.0G..1.0G), scale: 16]          || /step="any"/
		BigDecimal | [range: (0.0G..1.0G), scale: 19]          || /step="any"/
		BigDecimal | [range: (0.0G..1.0G), scale: 400]         || /step="any"/
	}

	def "the range input for a scaled BigDecimal property with value #value has the step #outputPattern"() {
		given:
		def model = [type: BigDecimal, property: "prop", value: value, constraints: buildConstraints([range: (0.0G..1.0G), scale: 2], BigDecimal, BigDecimalConstraint), persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /input type="range"/
		output =~ outputPattern

		where:
		value  || outputPattern
		0.05G  || /step="0.01"/
		0.005G || /step="any"/
	}

	def "input for a BigDecimal property with #constraints constraints has the step #outputPattern"() {
		given:
		def model = [type: BigDecimal, property: "prop", constraints: buildConstraints(constraints, BigDecimal, BigDecimalConstraint), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		constraints                | outputPattern
		[scale: 0]                 | /step="1"/
		[scale: 1]                 | /step="0.1"/
		[scale: 2]                 | /step="0.01"/
		[scale: 3]                 | /step="0.001"/
		[scale: 2, min: 0.05G]     | /step="0.01"/
		[scale: 2, min: 0.005G]    | /step="any"/
		[scale: 0, min: 0.5G]      | /step="any"/
		[scale: 15]                | /step="0.${'0' * 14}1"/
		[scale: 16]                | /step="any"/
		[scale: 19]                | /step="any"/
		[scale: 323]               | /step="any"/
		[scale: 400]               | /step="any"/
		[:]                        | /step="any"/
	}

	def "explicit step attribute is preserved even when a scale constraint is present (scale=#scale)"() {
		given:
		def model = [type: BigDecimal, property: "prop", constraints: buildConstraints([scale: scale]), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(null, model, [step: '0.05']) =~ /step="0.05"/

		where:
		scale << [2, 15, 16, 19, 400]
	}

	def "text input for a BigDecimal property with scale #scale above the HTML step cutoff omits step"() {
		given:
		def model = [type: BigDecimal, property: "prop", constraints: buildConstraints([scale: scale], BigDecimal, BigDecimalConstraint), persistentProperty: basicProperty]

		expect:
		!(tagLib.renderDefaultInput(null, model, [type: 'text']) =~ /step=/)

		where:
		scale << [16, 19, 400]
	}

	def "input for a scaled BigDecimal property with value #value and constraints #constraints has step #outputPattern"() {
		given:
		def model = [type: BigDecimal, property: "prop", value: value, constraints: buildConstraints(constraints, BigDecimal, BigDecimalConstraint), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		constraints                      | value  || outputPattern
		[scale: 2]                       | 0.05G  || /step="0.01"/
		[scale: 2]                       | 0.005G || /step="any"/
		[scale: 0]                       | 0.5G   || /step="any"/
		[scale: 2, min: BigDecimal.ZERO] | null   || /step="0.01"/
		[scale: 2, min: BigDecimal.ZERO] | 0.05G  || /step="0.01"/
		[scale: 2, min: BigDecimal.ZERO] | 0.005G || /step="any"/
		[scale: 2, min: 0.0G]            | 0.05G  || /step="0.01"/
		[scale: 2, min: 0.0G]            | 0.005G || /step="any"/
		[scale: 2, min: 0.05G]           | 0.005G || /step="any"/
		[scale: 0, min: BigDecimal.ZERO] | 0.5G   || /step="any"/
		[scale: 15]                      | 0.5G   || /step="0.${'0' * 14}1"/
		[scale: 16]                      | 0.5G   || /step="any"/
		[scale: 19]                      | 0.5G   || /step="any"/
	}

	def "explicit step attribute is preserved even when value is incompatible with scale step (#constraints)"() {
		given:
		def model = [type: BigDecimal, property: "prop", value: 0.005G, constraints: buildConstraints(constraints, BigDecimal, BigDecimalConstraint), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(null, model, [step: '0.05']) =~ /step="0.05"/

		where:
		constraints << [[scale: 2], [scale: 2, min: BigDecimal.ZERO]]
	}

	def "f:widget renders step #expectedStep for #property with value #value"() {
		given:
		tagLib.formFieldsTemplateService = Stub(FormFieldsTemplateService) {
			getTemplateFor('widget') >> 'widget'
			getWidgetPrefix() >> 'widget-'
		}
		def command = new ScaledStepCommand((property): value)

		when:
		def output = applyTemplate("<f:widget bean=\"bean\" property=\"${property}\"/>", [bean: command]).toString()

		then:
		output =~ /type="${expectedType}"/
		output =~ /step="${expectedStep}"/
		inputValue(output) == expectedValue

		where:
		property            | value  || expectedType | expectedStep              | expectedValue
		'zeroMinScaled'     | 0.005G || 'number'     | 'any'                     | '0.005'
		'zeroMinScaled'     | 0.05G  || 'number'     | '0.01'                    | '0.05'
		'scale15'           | 0.5G   || 'number'     | "0.${'0' * 14}1"          | '0.5'
		'scale16'           | 0.5G   || 'number'     | 'any'                     | '0.5'
		'scale19'           | 0.5G   || 'number'     | 'any'                     | '0.5'
		'rangeZeroMinScaled'| 0.005G || 'range'      | 'any'                     | '0.005'
		'rangeScale16'      | 0.5G   || 'range'      | 'any'                     | '0.5'
	}

	def "f:widget preserves explicit step when min is aligned and initial value is misaligned"() {
		given:
		tagLib.formFieldsTemplateService = Stub(FormFieldsTemplateService) {
			getTemplateFor('widget') >> 'widget'
			getWidgetPrefix() >> 'widget-'
		}
		def command = new ScaledStepCommand(zeroMinScaled: 0.005G)

		when:
		def output = applyTemplate('<f:widget bean="bean" property="zeroMinScaled" step="0.05"/>', [bean: command]).toString()

		then:
		output =~ /type="number"/
		output =~ /min="0"/
		output =~ /step="0.05"/
		inputValue(output) == '0.005'
	}

	def "input for a #type.simpleName property with #constraints constraints matches #outputPattern"() {
		given:
		def model = [type: type, property: "prop", constraints: buildConstraints(constraints, type, owner), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ outputPattern

		where:
		owner           | type    | constraints       | outputPattern
		DebugConstraint | Integer | [min: 0]          | /min="0"/
		DebugConstraint | Integer | [max: 10]         | /max="10"/
		DebugConstraint | Integer | [min: 0, max: 10] | /min="0"/
		DebugConstraint | Integer | [min: 0, max: 10] | /max="10"/
		Object | String  | [maxSize: 32]     | /maxlength="32"/
		Object | String  | [matches: /\d+/]  | /pattern="&#92;d\+"/
		Object | String  | [editable: false] | /readonly=""/
	}

	def "input for a #type.simpleName property with an inList constraint of #inListConstraint is a select"() {
		given:
		def model = [type: type, property: "prop", constraints: buildConstraints([inList: inListConstraint]), persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /select name="prop"/
		inListConstraint.every {
			output =~ /option value="$it"/
		}

		where:
		type   | inListConstraint
		int    | [1, 3, 5]
		String | ["catflap", "rubberplant", "marzipan"]
	}

	def "input for an optional #type.simpleName property #{constraints ? 'with #constraints constraints ' : ''}has a no-selection option"() {
		given:
		def model = [type: type, property: "prop", constraints: buildConstraints(constraints), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ /<option value=""><\/option>/

		where:
		type        | constraints
		Environment | [:]
		int         | [inList: [1, 3, 5]]
		String      | [inList: ["catflap", "rubberplant", "marzipan"]]
	}

	def "input for a required #type.simpleName property #{constraints ? 'with #constraints constraints ' : ''}has a no-selection option"() {
		given:
		def model = [type: type, property: "prop", constraints: buildConstraints(constraints), required: true, persistentProperty: basicProperty]

		expect:
		!(tagLib.renderDefaultInput(model) =~ /<option value=""><\/option>/)

		where:
		type        | constraints
		Environment | [:]
		int         | [inList: [1, 3, 5]]
		String      | [inList: ["catflap", "rubberplant", "marzipan"]]
	}

	def "input for a #description property is a select"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: persistentProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /select name="prop/
		output =~ /id="prop"/
		people.every {
			output =~ /option value="$it.id" >$it.name/
		}

		where:
		type   | persistentProperty | description
		Person | oneToOneProperty   | "one-to-one"
		Person | manyToOneProperty  | "many-to-one"
		Set    | manyToManyProperty | "many-to-many"
	}

	def "input for a #description property doesnt have .id at the end of the name"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: persistentProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /select name="prop"/
		output =~ /id="prop"/
		people.every {
			output =~ /option value="$it.id" >$it.name/
		}

		where:
		type   | persistentProperty | description
		Set    | manyToManyProperty | "many-to-many"
	}

	def "input for a #description property does have `.id` at the end of the name"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: persistentProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /select name="prop.id"/
		output =~ /id="prop"/
		people.every {
			output =~ /option value="$it.id" >$it.name/
		}

		where:
		type   | persistentProperty | description
		Person | oneToOneProperty   | "one-to-one"
		Person | manyToOneProperty  | "many-to-one"
	}

    def "input for a #description property is a select containing only entries specified in from parameter"() {
        given:
        def model = [type: type, property: "prop", constraints: null, persistentProperty: persistentProperty]

        when:
        def output = tagLib.renderDefaultInput(model, [from: simpsons])

        then:
        output =~ /select name="prop/
        output =~ /id="prop"/
        simpsons.every {
            output =~ /option value="$it.id" >$it.name/
        }
        !output.contains("Monty Burns")

        where:
        type   | persistentProperty | description
        Person | oneToOneProperty   | "one-to-one"
        Person | manyToOneProperty  | "many-to-one"
        Set    | manyToManyProperty | "many-to-many"
    }

	def "select for a #description property with a value of #value has the correct option selected"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: persistentProperty, value: value]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /option value="${people[1].id}" selected="selected" >${people[1].name}/

		where:
		type   | persistentProperty | description    | value
		Person | oneToOneProperty   | "one-to-one"   | people[1]
		Person | manyToOneProperty  | "many-to-one"  | people[1]
		Set    | manyToManyProperty | "many-to-many" | [people[1]]
	}

	def "input for #{required ? 'a required' : 'an optional'} #description property #{required ? 'has' : 'does not have'} a no-selection option"() {
		given:
		def model = [type: type, property: "prop", constraints: null, persistentProperty: persistentProperty, required: required]

		expect:
		tagLib.renderDefaultInput(model).contains('<option value="null"></option>') ^ required

		where:
		type   | persistentProperty | required | description
		Person | oneToOneProperty   | true     | "one-to-one"
		Person | manyToOneProperty  | true     | "many-to-one"
		Person | oneToOneProperty   | false    | "one-to-one"
		Person | manyToOneProperty  | false    | "many-to-one"
	}

	def "select for a many-to-many property has the multiple attribute"() {
		given:
		def model = [type: Set, property: "prop", constraints: null, persistentProperty: manyToManyProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ /multiple=""/
	}

	def "a one-to-many property has a list of links instead of an input"() {
		given:
		messageSource.addMessage("default.add.label", request.locale, "Add {0}")

		and:
		def model = [bean: [id: 1337], beanClass: Mock(PersistentEntity) { getDecapitalizedName() >> "thing"}, type: Set, property: "prop", constraints: null, persistentProperty: oneToManyProperty, value: people]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		people.every {
			output =~ /<a href="\/person\/show\/$it.id">$it.name<\/a>/
		}

		and:
		output.contains("""<a href="/person/create?thing.id=1337">Add Person</a>""")
	}
	
	@Issue('https://github.com/grails/fields/issues/56')
	def 'an enum with a toString method uses name instead of toString for the keys'() {
		given:
		def model = [type: EnumWithToString, property: "prop", constraints: null, persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /select name="prop"/
		EnumWithToString.values().every {
			output =~ /option value="${it.name()}" >${it.toString()}</
		}
	}

	@Issue('https://github.com/grails/fields/issues/56')
	def "enum with toString select and #type value has correct selected option"() {
		when:
		def model = [type: EnumWithToString, property: "prop", constraints: null, persistentProperty: basicProperty, value: value]
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /<option value="FIRST" selected="selected"/
		
		where:
		type 	| value
		"String"| EnumWithToString.FIRST
		"Enum"	| "FIRST"
	}

	@Issue('https://github.com/grails/fields/issues/93')
	def "enum select should respect constraint inList"() {
		given:
		def model = [type: EnumWithToString, property: "prop", constraints: buildConstraints([inList: inListConstraint]), persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model)

		then:
		output =~ /select name="prop"/
		inListConstraint.every {
			output =~ /option value="${it.name()}"/
		}
		notAllowed.every {
			!(output =~ /$it/)
		}

		where:
		inListConstraint									| notAllowed
		[EnumWithToString.FIRST,EnumWithToString.SECOND ] 	| [EnumWithToString.THIRD]
		[EnumWithToString.FIRST] 							| [EnumWithToString.THIRD, EnumWithToString.SECOND ]
	}

	@Issue("https://github.com/grails/fields/issues/50")
	def "string property with a widget type of textarea is rendered as a textArea"() {
		given:
		def model = [type: String, property: "prop", constraints: buildConstraints([widget:'textarea']), persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model) =~ /textarea name="prop"/
	}

	@Issue('https://github.com/grails/fields/issues/43')
	void 'input type can be overridden by supplying input-type parameter'() {
		given:
		def model = [type: propertyType, property: "prop", constraints: null, persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model, [type: typeAttribute]) =~ outputPattern

		where:
		propertyType | typeAttribute | outputPattern
		String       | 'search'      | /input type="search"/
		int          | 'range'       | /input type="range"/
		Integer      | 'range'       | /input type="range"/
	}

	@Issue('https://github.com/apache/grails-core/issues/15178')
	def "input value for a negative number with #locale locale uses ASCII minus sign"() {
		given:
		def model = [type: int, property: "salary", value: -42, constraints: null, persistentProperty: basicProperty]
		def object = new Employee(salary: -42)
		BeanPropertyAccessor accessor = factory.accessorFor(object, "salary")

		and:
		tagLib.localeResolver = new FixedLocaleResolver(Locale.forLanguageTag(locale.replace('_', '-')))

		when:
		def output = tagLib.renderDefaultInput(accessor, model) as String

		then: "value attribute contains ASCII minus (U+002D), not Unicode minus (U+2212)"
		output =~ /value="-/
		!output.contains('\u2212')

		where:
		locale << ['nb_NO', 'nn_NO', 'sv_SE', 'fi_FI', 'en_US']
	}

	@Issue(['https://github.com/apache/grails-core/issues/14220', 'https://github.com/apache/grails-core/issues/14212'])
	def "the value of a #type input for #property is the plain number #expected in #locale"() {
		given:
		request.addPreferredLocale(locale)
		def command = new NumberInputCommand(count: 1280, total: 1000000L, level: 1280, ratio: 1280.5d, amount: new BigDecimal('1280.50'), share: 1280.5d)

		when:
		def output = renderInput(command, property)

		then:
		output =~ /input type="${type}"/
		inputValue(output) == expected
		inputValue(output) ==~ VALID_FLOATING_POINT_NUMBER

		where:
		[locale, property, type, expected] << [
				[Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE, Locale.forLanguageTag('de-CH')],
				[
						['count', 'number', '1280'],
						['total', 'number', '1000000'],
						['ratio', 'number', '1280.5'],
						['amount', 'number', '1280.50'],
						['level', 'range', '1280'],
						['share', 'range', '1280.5'],
				]
		].combinations().collect { Locale l, List row -> [l] + row }
	}

	def "the value of a #propertyType.simpleName property in an input of type '#typeAttribute' is the plain number #expected"() {
		given:
		request.addPreferredLocale(Locale.GERMANY)
		def command = new NumberInputCommand(ratio: 1280.5d, amount: new BigDecimal('1E+3'))

		when:
		def output = renderInput(command, property, [type: typeAttribute])

		then:
		inputValue(output) == expected
		inputValue(output) ==~ VALID_FLOATING_POINT_NUMBER

		where:
		property | propertyType | typeAttribute || expected
		'ratio'  | Double       | 'number'      || '1280.5'
		'amount' | BigDecimal   | 'number'      || '1000'
		'amount' | BigDecimal   | 'Range'       || '1000'
	}

	def "a number in an input that is neither a number nor a range input is localized: #property with type '#typeAttribute' in #locale"() {
		given:
		request.addPreferredLocale(locale)
		def command = new NumberInputCommand(count: 1280, ratio: 1280.5d, amount: new BigDecimal('1000.00'))

		expect:
		inputValue(renderInput(command, property, typeAttribute ? [type: typeAttribute] : [:])) == expected

		where:
		locale         | property | typeAttribute || expected
		Locale.ENGLISH | 'ratio'  | 'text'        || '1280.5'
		Locale.GERMANY | 'ratio'  | 'text'        || '1280,5'
		Locale.ENGLISH | 'amount' | 'text'        || '1000'
		Locale.GERMANY | 'amount' | 'text'        || '1000'
		Locale.ENGLISH | 'count'  | 'text'        || '1,280'
		Locale.GERMANY | 'count'  | 'text'        || '1.280'
	}

	def "without localizing numbers the value of a #property input is #expected in #locale"() {
		given:
		request.addPreferredLocale(locale)
		tagLib.localizeNumbers = false
		def command = new NumberInputCommand(count: 1280, ratio: 1280.5d, amount: new BigDecimal('1E+3'))

		expect:
		inputValue(renderInput(command, property)) == expected

		where:
		locale         | property || expected
		Locale.ENGLISH | 'count'  || '1280'
		Locale.GERMANY | 'count'  || '1280'
		Locale.GERMANY | 'ratio'  || '1280.5'
		Locale.GERMANY | 'amount' || '1000'
	}

	def "BigDecimal default value on a null property renders without an exponent in a number input"() {
		given:
		def model = [type: BigDecimal, property: "amount", value: new BigDecimal('1E+3'), constraints: null, persistentProperty: basicProperty]

		expect:
		inputValue(tagLib.renderDefaultInput(model).toString()) == '1000'
	}

	def "large-scale BigDecimal value avoids exceeding the binder text length limit and round-trips"() {
		given:
		request.addPreferredLocale(Locale.GERMANY)
		def rendered = new NumberInputCommand(amount: value)
		def output = renderInput(rendered, 'amount')
		def submitted = inputValue(output)

		when:
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [amount: submitted])

		then:
		output =~ /input type="${expectedType}"/
		submitted.length() <= 1000
		submitted == expectedText
		!bindingResult?.hasErrors()
		bound.amount == value

		where:
		value                                  || expectedType | expectedText
		BigDecimal.ONE.setScale(999)           || 'number'     | '1'
		new BigDecimal('1.5').setScale(999)    || 'number'     | '1.5'
		new BigDecimal('.' + ('1' * 999))      || 'number'     | '.' + ('1' * 999)
		new BigDecimal('-.' + ('1' * 998))     || 'number'     | '-.' + ('1' * 998)
		new BigDecimal(BigInteger.ONE, 999)    || 'number'     | '1E-999'
		new BigDecimal(BigInteger.ONE, 998)        || 'number'     | '0.' + ('0' * 997) + '1'
		new BigDecimal(BigInteger.ONE, -1000)      || 'text'       | '1E+1000'
		new BigDecimal('1' + ('0' * 1000))         || 'text'       | '1E+1000'
		new BigDecimal(('1' * 997) + 'e10')         || 'text'       | ('1' * 997) + 'e10'
		new BigDecimal('-' + ('1' * 996) + 'e10')   || 'text'       | '-' + ('1' * 996) + 'e10'
		new BigDecimal('.' + ('1' * 995) + 'e-5')   || 'number'     | '.' + ('1' * 995) + 'e-5'
		new BigDecimal('-.' + ('1' * 995) + 'e-5')  || 'number'     | '-.' + ('1' * 995) + 'e-5'
	}

	def "BigDecimal value outside finite floating-point range falls back to an unlocalized text input and round-trips (localizeNumbers=#localize)"() {
		given:
		request.addPreferredLocale(Locale.GERMANY)
		tagLib.localizeNumbers = localize
		def rendered = new NumberInputCommand(amount: value)
		def output = renderInput(rendered, 'amount')
		def submitted = inputValue(output)

		when:
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [amount: submitted])

		then:
		output =~ /input type="text"/
		!(output =~ /step=/)
		submitted == expectedText
		!bindingResult?.hasErrors()
		bound.amount == value

		where:
		localize | value                                  || expectedText
		true     | new BigDecimal('9' * 310)              || '9' * 310
		false    | new BigDecimal('9' * 310)              || '9' * 310
		true     | new BigDecimal('-' + ('9' * 310))      || '-' + ('9' * 310)
		false    | new BigDecimal(BigInteger.ONE, -1000)  || '1E+1000'
	}

	def "BigInteger value outside finite floating-point range falls back to an unlocalized text input and round-trips"() {
		given:
		request.addPreferredLocale(Locale.GERMANY)
		def value = new BigInteger('9' * 310)
		def rendered = new NumberInputCommand(bigCount: value)
		def output = renderInput(rendered, 'bigCount')
		def submitted = inputValue(output)

		when:
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [bigCount: submitted])

		then:
		output =~ /input type="text"/
		submitted == '9' * 310
		!bindingResult?.hasErrors()
		bound.bigCount == value
	}

	def "a String value '#description' outside finite floating-point range falls back to an unlocalized text input and round-trips"() {
		given: 'the value a value or default attribute gives a BigDecimal property, which reaches the widget as a String'
		request.addPreferredLocale(Locale.GERMANY)
		def model = [type: BigDecimal, property: 'amount', value: value, constraints: null, persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model).toString()
		def submitted = inputValue(output)
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [amount: submitted])

		then:
		output =~ /input type="text"/
		!(output =~ /step=/)
		submitted == value
		!bindingResult?.hasErrors()
		bound.amount == new BigDecimal(value)

		where:
		description   | value
		'9 x 310'     | '9' * 310
		'1E+400'      | '1E+400'
	}

	def "a finite HTML floating-point String value '#value' keeps the number input"() {
		given:
		def model = [type: BigDecimal, property: 'amount', value: value, constraints: null, persistentProperty: basicProperty]

		expect:
		tagLib.renderDefaultInput(model).toString() =~ /input type="number"/

		where:
		value << ['1280.5', '1E+300', '.5', '-0.5', '']
	}

	def "a non-HTML floating-point String value '#value' falls back to a text input preserving the value"() {
		given:
		def model = [type: BigDecimal, property: 'amount', value: value, constraints: null, persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(model).toString()

		then:
		output =~ /input type="text"/
		!(output =~ /step=/)
		inputValue(output) == value

		where:
		value << ['1,5', '1,280', '+1.5', '1.5d', 'abc']
	}

	def "localized decimal String value override falls back to text and binds back under German locale"() {
		given:
		request.addPreferredLocale(Locale.GERMANY)
		def command = new NumberInputCommand()
		BeanPropertyAccessor accessor = factory.accessorFor(command, 'amount')
		def model = [type: BigDecimal, property: 'amount', value: '1,5', constraints: accessor.constraints, persistentProperty: basicProperty]

		when:
		def output = tagLib.renderDefaultInput(accessor, model, [:]).toString()
		def submitted = inputValue(output)
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [amount: submitted])

		then:
		output =~ /input type="text"/
		submitted == '1,5'
		!bindingResult?.hasErrors()
		bound.amount == 1.5
	}

	@Issue(['https://github.com/apache/grails-core/issues/14220', 'https://github.com/apache/grails-core/issues/14212'])
	def "the value rendered for #property in #locale binds back to #value"() {
		given:
		request.addPreferredLocale(locale)
		def rendered = new NumberInputCommand((property): value)
		def submitted = inputValue(renderInput(rendered, property))

		when:
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [(property): submitted])

		then:
		!bindingResult?.hasErrors()
		bound[property] == value

		where:
		[locale, property, value] << [
				[Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE, Locale.forLanguageTag('de-CH')],
				[
						['count', 1280],
						['count', -1280],
						['total', 1000000L],
						['level', 1280],
						['ratio', 1280.5d],
						['ratio', -0.5d],
						['ratio', 1280d],
						['share', 1280.5d],
						['amount', new BigDecimal('1280.5')],
						['amount', new BigDecimal('0.001')],
						['amount', new BigDecimal('1E+3')],
				]
		].combinations().collect { Locale l, List row -> [l] + row }
	}

	def "the localized value rendered for #property in a text input in #locale binds back to #value"() {
		given:
		request.addPreferredLocale(locale)
		def rendered = new NumberInputCommand((property): value)
		def submitted = inputValue(renderInput(rendered, property, [type: 'text']))

		when:
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [(property): submitted])

		then:
		!bindingResult?.hasErrors()
		bound[property] == value

		where:
		[locale, property, value] << [
				[Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE, Locale.forLanguageTag('de-CH')],
				[
						['count', 1280],
						['total', 1000000L],
						['ratio', 1280.5d],
						['ratio', 1280d],
						['rate', 1280.5f],
						['rate', 1280f],
						['amount', new BigDecimal('1280.5')],
						['amount', new BigDecimal('1000.00')],
				]
		].combinations().collect { Locale l, List row -> [l] + row }
	}

	def "#tag renders #property (#value) in a text input in #locale without grouping on decimals and binds back"() {
		given:
		request.addPreferredLocale(locale)
		def bean = new NumberInputCommand((property): value)

		when:
		def output = renderWidget(template, [bean: bean, property: property])
		def submitted = inputValue(output)
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [(property): submitted])

		then:
		output =~ /type="text"/
		!bindingResult?.hasErrors()
		bound[property] == value

		where:
		[locale, tag, template, property, value] << [
				[Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE, Locale.forLanguageTag('de-CH')],
				[
						['f:widget', '<f:widget bean="${bean}" property="${property}" type="text"/>'],
						['f:field', '<f:field bean="${bean}" property="${property}" widget-type="text"/>'],
				],
				[
						['ratio', 1280d],
						['ratio', 1280.5d],
						['amount', new BigDecimal('1000.00')],
						['amount', new BigDecimal('1280.5')],
				]
		].combinations().collect { Locale l, List tagRow, List propRow -> [l] + tagRow + propRow }
	}

	def "f:widget renders the numeric override #value of the integral property #property as #expected in #locale, which binds back"() {
		given: 'a property whose own value differs from the override'
		request.addPreferredLocale(locale)
		def bean = new NumberInputCommand((property): 7)

		when:
		def output = renderWidget('<f:widget bean="${bean}" property="${property}" value="${value}"/>', [bean: bean, property: property, value: value])
		def submitted = inputValue(output)
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [(property): submitted])

		then:
		output =~ /type="${property == 'level' ? 'range' : 'number'}"/
		submitted == expected
		!bindingResult?.hasErrors()
		bound[property] == new BigInteger(expected)

		where:
		[locale, property, value, expected] << [
				[Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE, Locale.forLanguageTag('de-CH')],
				[
						['count', new BigDecimal('1.000'), '1'],
						['count', new BigDecimal('-1.000'), '-1'],
						['count', new BigDecimal('1E+3'), '1000'],
						['count', BigDecimal.ONE.setScale(20), '1'],
						['count', 1.0d, '1'],
						['count', 1.0f, '1'],
						['count', -0.0d, '0'],
						['count', 1.5d, '1'],
						['count', new BigDecimal('-0.5'), '0'],
						['count', 1280L, '1280'],
						['small', new BigDecimal('1.000'), '1'],
						['primitiveCount', 1.0d, '1'],
						['total', 1.0E10d, '10000000000'],
						['bigCount', new BigDecimal('1.000'), '1'],
						['level', new BigDecimal('1280.000'), '1280'],
				]
		].combinations().collect { Locale l, List row -> [l] + row }
	}

	def "an integral BigDecimal override outside the finite floating-point range of a BigInteger property binds back"() {
		given:
		request.addPreferredLocale(Locale.GERMANY)
		def value = new BigDecimal(('9' * 310) + '.000')

		when:
		def output = renderWidget('<f:widget bean="${bean}" property="bigCount" value="${value}"/>', [bean: new NumberInputCommand(), value: value])
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [bigCount: inputValue(output)])

		then:
		output =~ /type="text"/
		!bindingResult?.hasErrors()
		bound.bigCount == new BigInteger('9' * 310)
	}

	def "a BigDecimal override #value with an extreme scale of an integral property renders as #expected"() {
		expect:
		inputValue(renderWidget('<f:widget bean="${bean}" property="bigCount" value="${value}"/>', [bean: new NumberInputCommand(), value: value])) == expected

		where:
		value                                            || expected
		new BigDecimal('100E+2147483647')                || '1.00E+2147483649'
		new BigDecimal(BigInteger.ONE, Integer.MAX_VALUE) || '0'
		new BigDecimal(BigInteger.ZERO, -2000)           || '0'
	}

	def "the String override '#value' of an integral property renders as #expectedType in #locale and binds as #expected"() {
		given:
		request.addPreferredLocale(locale)

		when:
		def output = renderWidget('<f:widget bean="${bean}" property="count" value="${value}"/>', [bean: new NumberInputCommand(count: 7), value: value])
		def submitted = inputValue(output)
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [count: submitted])

		then: 'a text that only the locale can read is not shown by a number input, which would read it differently'
		output =~ /type="${expectedType}"/
		submitted == value
		!bindingResult?.hasErrors()
		bound.count == expected

		where:
		locale         | value   || expectedType | expected
		Locale.GERMANY | '1.000' || 'text'       | 1000
		Locale.ENGLISH | '1.000' || 'text'       | 1
		Locale.ENGLISH | '1,000' || 'text'       | 1000
		Locale.GERMANY | '1000'  || 'number'     | 1000
	}

	def "the String override of an integral property in an explicit number input is written as digits"() {
		given:
		request.addPreferredLocale(Locale.GERMANY)

		expect: 'the number a browser reads from the plain form'
		inputValue(renderWidget('<f:widget bean="${bean}" property="count" type="number" value="1.000"/>', [bean: new NumberInputCommand(count: 7)])) == '1'
	}

	def "a #value #property renders as the locale writes it in #locale and binds back"() {
		given:
		request.addPreferredLocale(locale)

		when:
		def output = renderWidget('<f:widget bean="${bean}" property="${property}"/>', [bean: new NumberInputCommand((property): value), property: property])
		def submitted = inputValue(output)
		def bound = new NumberInputCommand()
		def bindingResult = DataBindingUtils.bindObjectToInstance(bound, [(property): submitted])

		then:
		output =~ /type="text"/
		submitted == expected
		!bindingResult?.hasErrors()
		bound[property] == value

		where:
		[locale, property, value, expected] << [
				[Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE, Locale.forLanguageTag('de-CH'), Locale.forLanguageTag('sv-SE')],
				[
						['ratio', Double.POSITIVE_INFINITY, '\u221E'],
						['ratio', Double.NEGATIVE_INFINITY, '-\u221E'],
						['ratio', Double.NaN, 'NaN'],
						['rate', Float.POSITIVE_INFINITY, '\u221E'],
						['rate', Float.NEGATIVE_INFINITY, '-\u221E'],
				]
		].combinations().collect { Locale l, List row -> [l] + row }
	}

	def "without localizing numbers an infinite value is not localized"() {
		given:
		tagLib.localizeNumbers = false

		expect:
		inputValue(renderInput(new NumberInputCommand(ratio: Double.POSITIVE_INFINITY), 'ratio')) == 'Infinity'
	}

	private static final Pattern VALID_FLOATING_POINT_NUMBER = ~/-?(\d+(\.\d+)?|\.\d+)([eE][-+]?\d+)?/

	private String renderWidget(String template, Map model) {
		tagLib.formFieldsTemplateService = Stub(FormFieldsTemplateService) {
			getWidgetPrefix() >> null
		}
		applyTemplate(template, model)
	}

	private String renderInput(Object bean, String property, Map attrs = [:]) {
		BeanPropertyAccessor accessor = factory.accessorFor(bean, property)
		def model = [type: accessor.propertyType, property: property, value: accessor.value, constraints: accessor.constraints, persistentProperty: basicProperty]
		tagLib.renderDefaultInput(accessor, model, attrs).toString()
	}

	// the value as a browser reads it from the attribute, so with character references such as &rsquo; decoded
	private static String inputValue(String output) {
		def matcher = output =~ /value="([^"]*)"/
		assert matcher.find() : output
		matcher.group(1).decodeHTML()
	}

}

enum EnumWithToString {
	FIRST("first"),
	SECOND("second"),
	THIRD("third")
	
	private String str
	
	private EnumWithToString(String str) {
		this.str = str
	}
	
	public String toString() {
		return str
	}
}

class DebugConstraint {
	Integer prop
}

class BigDecimalConstraint {
	BigDecimal prop
}

class NumberInputCommand implements Validateable {
	Integer count
	int primitiveCount
	Short small
	Float rate
	Long total
	Integer level
	Double ratio
	Double share
	BigDecimal amount
	BigInteger bigCount

	static constraints = {
		level range: 0..5000
		share range: 0d..5000d
	}
}

class ScaledStepCommand implements Validateable {
	BigDecimal zeroMinScaled
	BigDecimal scale15
	BigDecimal scale16
	BigDecimal scale19
	BigDecimal rangeZeroMinScaled
	BigDecimal rangeScale16

	static constraints = {
		zeroMinScaled min: BigDecimal.ZERO, scale: 2, nullable: true
		scale15 scale: 15, nullable: true
		scale16 scale: 16, nullable: true
		scale19 scale: 19, nullable: true
		rangeZeroMinScaled range: 0.0G..1.0G, scale: 2, nullable: true
		rangeScale16 range: 0.0G..1.0G, scale: 16, nullable: true
	}
}

class Thing {

}