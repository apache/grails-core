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

import grails.plugin.formfields.mock.Person
import grails.plugins.GrailsPluginManager
import grails.testing.services.ServiceUnitTest
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.gsp.io.GroovyPageResourceScriptSource
import org.springframework.core.io.ByteArrayResource
import org.springframework.validation.FieldError
import spock.lang.*

import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.scaffolding.model.property.Constrained

@Issue('https://github.com/grails/fields/issues/5')
class TemplateLookupCachingSpec extends BuildsAccessorFactory implements ServiceUnitTest<FormFieldsTemplateService> {

	GrailsConventionGroovyPageLocator mockGroovyPageLocator = Mock()

	@Shared
	BeanPropertyAccessorFactory beanPropertyAccessorFactory

	Person person = new Person(name: 'Bart Simpson', password: 'eatmyshorts')

	void setupSpec() {
		beanPropertyAccessorFactory = getFactory()
	}

	def setup() {
		service.pluginManager = applicationContext.getBean(GrailsPluginManager)
		service.groovyPageLocator = mockGroovyPageLocator
	}

	void 'a template is looked up the first time it is required'() {
		given:
		def templateResource = new GroovyPageResourceScriptSource('/_fields/person/name/_widget.gsp', new ByteArrayResource('PERSON NAME TEMPLATE'.getBytes('UTF-8')))

		and:
		def property = beanPropertyAccessorFactory.accessorFor(person, 'name')

		when:
		def template = service.findTemplate(property, 'input', null, null)

		then:
		template.path == '/_fields/person/name/input'

		and:
		1 * mockGroovyPageLocator.findTemplateByPath(_) >> templateResource
	}

	void 'the next time the template is cached'() {
		given:
		def templateResource = new GroovyPageResourceScriptSource('/_fields/person/name/_widget.gsp', new ByteArrayResource('PERSON NAME TEMPLATE'.getBytes('UTF-8')))

		and:
		def property = beanPropertyAccessorFactory.accessorFor(person, 'name')

		when: 'calling it the first time'
		def template = service.findTemplate(property, 'input', null, null)

		then: 'the template path is correct'
		template.path == '/_fields/person/name/input'

		and: 'the template was found by the service'
		1 * mockGroovyPageLocator.findTemplateByPath(_) >> templateResource

		when: 'calling it the second time'
		template = service.findTemplate(property, 'input', null, null)

		then: 'the template path is still correct'
		template.path == '/_fields/person/name/input'

		and: 'The mockGroovyPageLocator is only called the first time'
		0 * mockGroovyPageLocator.findTemplateByPath(_)
	}

	void 'a template for a different property is cached separately'() {
		given:
		def templateResource = new GroovyPageResourceScriptSource('/_fields/person/password/_widget.gsp', new ByteArrayResource('PERSON PASSWORD TEMPLATE'.getBytes('UTF-8')))

		and:
		def property = beanPropertyAccessorFactory.accessorFor(person, 'password')

		when:
		def template = service.findTemplate(property, 'input', null, null)

		then:
		template.path == '/_fields/person/password/input'

		and:
		1 * mockGroovyPageLocator.findTemplateByPath(_) >> templateResource
	}

	void 'a different template for the same property is cached separately'() {
		given:
		def templateResource = new GroovyPageResourceScriptSource('/_fields/person/name/_widget.gsp', new ByteArrayResource('PERSON NAME TEMPLATE 2'.getBytes('UTF-8')))

		and:
		def property = beanPropertyAccessorFactory.accessorFor(person, 'name')

		when:
		def template = service.findTemplate(property, 'field', null, null)

		then:
		template.path == '/_fields/person/name/field'

		and:
		1 * mockGroovyPageLocator.findTemplateByPath(_) >> templateResource
	}

	@Issue('https://github.com/apache/grails-core/issues/16162')
	void 'distinct accessors for the same property shape share the cache'() {
		given:
		def templateResource = new GroovyPageResourceScriptSource('/_fields/templateLookupCachingCommand/stringProperty/_widget.gsp', new ByteArrayResource('BEAN PROPERTY TEMPLATE'.getBytes('UTF-8')))

		and:
		def bean1 = new TemplateLookupCachingCommand(stringProperty: 'Bart Simpson')
		def bean2 = new TemplateLookupCachingCommand(stringProperty: 'Lisa Simpson')
		def property1 = beanPropertyAccessorFactory.accessorFor(bean1, 'stringProperty')
		def property2 = beanPropertyAccessorFactory.accessorFor(bean2, 'stringProperty')

		and: 'accessors retain distinct request beans, so accessor-keyed memoization would miss'
		assert !property1.is(property2)
		assert property1 != property2

		when: 'calling it the first time'
		def template = service.findTemplate(property1, 'input', null, null)

		then: 'the template path is correct'
		template.path == '/_fields/templateLookupCachingCommand/stringProperty/input'

		and: 'the template was found by the service'
		1 * mockGroovyPageLocator.findTemplateByPath(_) >> templateResource

		when: 'calling it with a different accessor for the same lookup shape'
		template = service.findTemplate(property2, 'input', null, null)

		then: 'the template path is still correct'
		template.path == '/_fields/templateLookupCachingCommand/stringProperty/input'

		and: 'the locator is only called for the first accessor'
		0 * mockGroovyPageLocator.findTemplateByPath(_)
	}

    void 'that there is no template is only found out once'() {
        given:
        def property = beanPropertyAccessorFactory.accessorFor(new TemplateLookupCachingCommand(), 'otherProperty')

        when:
        def template = service.findTemplate(property, 'input', null, null)

        then:
        !template
        (1.._) * mockGroovyPageLocator.findTemplateByPath(_) >> null

        when:
        template = service.findTemplate(property, 'input', null, null)

        then:
        !template
        0 * mockGroovyPageLocator.findTemplateByPath(_)
    }

    void 'the templates folder and the theme are part of what a template is cached for'() {
        given:
        def property = beanPropertyAccessorFactory.accessorFor(new TemplateLookupCachingCommand(), 'otherProperty')
        mockGroovyPageLocator.findTemplateByPath(_) >> { String path ->
            path in ['/_fields/folder/input', '/_fields/_themes/dark/default/input'] ?
                    new GroovyPageResourceScriptSource(path, new ByteArrayResource('TEMPLATE'.getBytes('UTF-8'))) : null
        }

        expect:
        2.times {
            assert !service.findTemplate(property, 'input', null, null)
            assert service.findTemplate(property, 'input', 'folder', null).path == '/_fields/folder/input'
            assert service.findTemplate(property, 'input', null, 'dark').path == '/_fields/_themes/dark/default/input'
        }
    }

    void 'there is no template name for a null property while the lookup cache is enabled'() {
        expect:
        2.times {
            assert service.getTemplateFor(null) == null
        }
    }

    void 'the template name configured for a null property is used while the lookup cache is enabled'() {
        given:
        config.put('grails.plugin.fields.null', 'configured')

        expect:
        2.times {
            assert service.getTemplateFor(null) == 'configured'
        }

        cleanup:
        config.remove('grails.plugin.fields.null')
    }

    void 'the name of a template is only resolved once while the lookup cache is enabled'() {
        given:
        config.put('grails.plugin.fields.wrapper', 'first')

        expect:
        service.getTemplateFor('wrapper') == 'first'
        service.getTemplateFor('widget') == 'widget'

        when:
        config.put('grails.plugin.fields.wrapper', 'second')

        then:
        service.getTemplateFor('wrapper') == 'first'

        cleanup:
        config.remove('grails.plugin.fields.wrapper')
    }

    void 'a template added while the lookup cache is disabled is found'() {
        given:
        config.put(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE, true)
        def templateResource = new GroovyPageResourceScriptSource('/_fields/templateLookupCachingCommand/addedProperty/_widget.gsp', new ByteArrayResource('ADDED'.getBytes('UTF-8')))
        def property = beanPropertyAccessorFactory.accessorFor(new TemplateLookupCachingCommand(), 'addedProperty')

        when:
        def template = service.findTemplate(property, 'input', null, null)

        then:
        !template
        (1.._) * mockGroovyPageLocator.findTemplateByPath(_) >> null

        when:
        template = service.findTemplate(property, 'input', null, null)

        then:
        template.path == '/_fields/templateLookupCachingCommand/addedProperty/input'
        1 * mockGroovyPageLocator.findTemplateByPath(_) >> templateResource

        cleanup:
        config.remove(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE)
    }

    void 'property names that are in none of the paths share the lookup when #scenario'() {
        given:
        List<String> lookups = recordLookups(existingPaths)

        when:
        List<Map> templates = (1..250).collect {
            service.findTemplate(beanPropertyAccessorFactory.accessorFor(null, "customField$it"), 'wrapper', null)
        }

        then:
        templates*.path.unique() == [expectedPath]
        lookups == ['/_fields/object/wrapper', '/_fields/default/wrapper']

        where:
        scenario                         | existingPaths                || expectedPath
        'there is a default wrapper'     | ['/_fields/default/wrapper'] || '/_fields/default/wrapper'
        'there is none of the templates' | []                           || null
    }

    void 'property names are looked up separately without a bean when there is a #scenario'() {
        given:
        webRequest.controllerNamespace = controllerNamespace
        webRequest.controllerName = controllerName
        List<String> paths = ['name', 'password'].collect { "/$folder/$it/wrapper".toString() }
        recordLookups(paths)

        expect:
        2.times {
            assert service.findTemplate(beanPropertyAccessorFactory.accessorFor(null, 'name'), 'wrapper', null).path == paths[0]
            assert service.findTemplate(beanPropertyAccessorFactory.accessorFor(null, 'password'), 'wrapper', null).path == paths[1]
        }

        cleanup:
        webRequest.controllerNamespace = null
        webRequest.controllerName = null

        where:
        scenario               | controllerNamespace | controllerName || folder
        'controller'           | null                | 'person'       || 'person'
        'controller namespace' | 'admin'             | null           || 'admin'
    }

    void 'a reloaded class shares the lookups of the class it replaces'() {
        given:
        List<String> lookups = recordLookups([])

        when:
        List<Class> types = (1..25).collect {
            Class type = loadClass('class ReloadableBean { Object count }', 'ReloadableBean')
            assert !service.findTemplate(beanPropertyAccessorFactory.accessorFor(type.getDeclaredConstructor().newInstance(), 'count'), 'wrapper', null, null)
            type
        }

        then:
        types.toSet().size() == 25
        lookups == ['/_fields/reloadableBean/count/wrapper', '/_fields/object/wrapper', '/_fields/default/wrapper']
    }

    void 'a class reloaded with another superclass is looked up separately, as the #role'() {
        given:
        String path = "/_fields/secondBase/${role == 'bean type' ? 'count/' : ''}wrapper"
        recordLookups([path])

        expect:
        2.times {
            assert !service.findTemplate(accessorForReloaded('FirstBase', property), 'wrapper', null, null)
            assert service.findTemplate(accessorForReloaded('SecondBase', property), 'wrapper', null, null).path == path
        }

        where:
        role            | property
        'bean type'     | 'count'
        'property type' | 'self'
    }

    void 'custom BeanPropertyAccessor beanSuperclasses ordering is honored when cacheDisabled is #cacheDisabled'() {
        given:
        if (cacheDisabled) {
            config.put(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE, true)
        }
        String firstPath = '/_fields/customBeanSuperOne/stringProperty/wrapper'
        String secondPath = '/_fields/customBeanSuperTwo/stringProperty/wrapper'
        List<String> lookups = recordLookups([firstPath, secondPath])
        BeanPropertyAccessor firstOrder = new CustomSuperclassBeanPropertyAccessor(
                TemplateLookupCachingCommand, 'stringProperty', String,
                [CustomBeanSuperOne, CustomBeanSuperTwo], [])
        BeanPropertyAccessor secondOrder = new CustomSuperclassBeanPropertyAccessor(
                TemplateLookupCachingCommand, 'stringProperty', String,
                [CustomBeanSuperTwo, CustomBeanSuperOne], [])

        when:
        Map firstResult = service.findTemplate(firstOrder, 'wrapper', null, null)
        Map secondResult = service.findTemplate(secondOrder, 'wrapper', null, null)
        int lookupsAfterFirstPass = lookups.size()
        Map firstRepeated = service.findTemplate(firstOrder, 'wrapper', null, null)
        Map secondRepeated = service.findTemplate(secondOrder, 'wrapper', null, null)

        then:
        firstResult.path == firstPath
        secondResult.path == secondPath
        firstRepeated.path == firstPath
        secondRepeated.path == secondPath
        cacheDisabled ? lookups.size() == lookupsAfterFirstPass * 2 : lookups.size() == lookupsAfterFirstPass

        cleanup:
        config.remove(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE)

        where:
        cacheDisabled << [false, true]
    }

    void 'custom BeanPropertyAccessor propertyTypeSuperclasses ordering is honored when cacheDisabled is #cacheDisabled'() {
        given:
        if (cacheDisabled) {
            config.put(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE, true)
        }
        String firstPath = '/_fields/customPropSuperOne/wrapper'
        String secondPath = '/_fields/customPropSuperTwo/wrapper'
        List<String> lookups = recordLookups([firstPath, secondPath])
        BeanPropertyAccessor firstOrder = new CustomSuperclassBeanPropertyAccessor(
                TemplateLookupCachingCommand, 'stringProperty', String,
                [], [CustomPropSuperOne, CustomPropSuperTwo])
        BeanPropertyAccessor secondOrder = new CustomSuperclassBeanPropertyAccessor(
                TemplateLookupCachingCommand, 'stringProperty', String,
                [], [CustomPropSuperTwo, CustomPropSuperOne])

        when:
        Map firstResult = service.findTemplate(firstOrder, 'wrapper', null, null)
        Map secondResult = service.findTemplate(secondOrder, 'wrapper', null, null)
        int lookupsAfterFirstPass = lookups.size()
        Map firstRepeated = service.findTemplate(firstOrder, 'wrapper', null, null)
        Map secondRepeated = service.findTemplate(secondOrder, 'wrapper', null, null)

        then:
        firstResult.path == firstPath
        secondResult.path == secondPath
        firstRepeated.path == firstPath
        secondRepeated.path == secondPath
        cacheDisabled ? lookups.size() == lookupsAfterFirstPass * 2 : lookups.size() == lookupsAfterFirstPass

        cleanup:
        config.remove(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE)

        where:
        cacheDisabled << [false, true]
    }

    private BeanPropertyAccessor accessorForReloaded(String superclass, String property) {
        Class type = loadClass("class $superclass { }\nclass ReloadedSubclass extends $superclass { Object count; ReloadedSubclass self }", 'ReloadedSubclass')
        beanPropertyAccessorFactory.accessorFor(type.getDeclaredConstructor().newInstance(), property)
    }

    private static Class loadClass(String source, String name) {
        GroovyClassLoader loader = new GroovyClassLoader(TemplateLookupCachingSpec.classLoader)
        loader.parseClass(source)
        loader.loadClass(name)
    }

    private List<String> recordLookups(List<String> existingPaths) {
        List<String> lookups = []
        mockGroovyPageLocator.findTemplateByPath(_) >> { String path ->
            lookups << path
            path in existingPaths ? new GroovyPageResourceScriptSource(path, new ByteArrayResource('TEMPLATE'.getBytes('UTF-8'))) : null
        }
        lookups
    }

}

class TemplateLookupCachingCommand {
	String stringProperty
    String otherProperty
    String addedProperty
}

class CustomBeanSuperOne {}

class CustomBeanSuperTwo {}

class CustomPropSuperOne {}

class CustomPropSuperTwo {}

class CustomSuperclassBeanPropertyAccessor implements BeanPropertyAccessor {

    final Class beanType
    final String propertyName
    final Class propertyType
    final List<Class> beanSuperclasses
    final List<Class> propertyTypeSuperclasses

    CustomSuperclassBeanPropertyAccessor(Class beanType, String propertyName, Class propertyType,
                                         List<Class> beanSuperclasses, List<Class> propertyTypeSuperclasses) {
        this.beanType = beanType
        this.propertyName = propertyName
        this.propertyType = propertyType
        this.beanSuperclasses = beanSuperclasses
        this.propertyTypeSuperclasses = propertyTypeSuperclasses
    }

    @Override
    Object getRootBean() { null }

    @Override
    Class getRootBeanType() { beanType }

    @Override
    String getPathFromRoot() { propertyName }

    @Override
    PersistentEntity getEntity() { null }

    @Override
    Object getValue() { null }

    @Override
    PersistentProperty getDomainProperty() { null }

    @Override
    Constrained getConstraints() { null }

    @Override
    List<String> getLabelKeys() { Collections.emptyList() }

    @Override
    String getDefaultLabel() { propertyName }

    @Override
    List<FieldError> getErrors() { Collections.emptyList() }

    @Override
    boolean isRequired() { false }

    @Override
    boolean isInvalid() { false }
}
