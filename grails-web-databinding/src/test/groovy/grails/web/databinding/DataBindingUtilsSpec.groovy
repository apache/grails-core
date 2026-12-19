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
package grails.web.databinding

import spock.lang.Specification

import org.springframework.context.ApplicationContext
import org.springframework.context.support.StaticApplicationContext
import org.springframework.validation.BindingResult
import org.springframework.validation.Errors

import grails.config.Settings
import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.databinding.CollectionDataBindingSource
import grails.databinding.DataBinder
import grails.databinding.DataBindingSource
import grails.databinding.SimpleMapDataBindingSource
import grails.databinding.converters.ValueConverter
import grails.databinding.errors.BindingError
import grails.databinding.events.DataBindingListener
import grails.databinding.events.DataBindingListenerAdapter
import grails.util.Holders
import grails.web.mime.MimeTypeResolver
import org.grails.config.PropertySourcesConfig
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.proxy.ProxyFactory
import org.grails.web.databinding.BindingIncludeLists
import org.grails.web.databinding.DefaultASTDatabindingHelper
import org.grails.web.databinding.GeneratedDatabindingWhiteList
import org.grails.web.databinding.bindingsource.DataBindingSourceRegistry
import org.grails.web.databinding.bindingsource.DefaultDataBindingSourceRegistry

class DataBindingUtilsSpec extends Specification {

    private GrailsApplication previousApplication

    void setup() {
        previousApplication = Holders.findApplication()
    }

    void cleanup() {
        Holders.setGrailsApplication(previousApplication)
    }

    void 'test binding a class which does not declare a data binding whitelist'() {
        given:
        def command = new NoWhitelistCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(command, [name: 'Grails', version: '8'])

        then: 'the absence of a whitelist places no restriction on the binding'
        bindingResult == null
        command.name == 'Grails'
        command.version == '8'

        when: 'the same class is bound again'
        def secondCommand = new NoWhitelistCommand()
        DataBindingUtils.bindObjectToInstance(secondCommand, [name: 'Apache Grails', version: '8.0'])

        then:
        secondCommand.name == 'Apache Grails'
        secondCommand.version == '8.0'
    }

    void 'test the whitelist field is read only once per class'() {
        when: 'a class whose whitelist field does not hold a list is bound'
        def command = new MutableWhitelistCommand()
        DataBindingUtils.bindObjectToInstance(command, [name: 'Grails', version: '8'])

        then: 'there is no usable include list, so every property is bound'
        command.name == 'Grails'
        command.version == '8'

        when: 'the whitelist field is given a usable value and another instance is bound'
        MutableWhitelistCommand.$defaultDatabindingWhiteList = ['name']
        def secondCommand = new MutableWhitelistCommand()
        DataBindingUtils.bindObjectToInstance(secondCommand, [name: 'Grails', version: '8'])

        then: 'the cached include list is used, the field is not read a second time'
        secondCommand.name == 'Grails'
        secondCommand.version == '8'
    }

    void 'test a declared whitelist restricts the bound properties'() {
        given:
        def command = new WhitelistedCommand()

        when:
        DataBindingUtils.bindObjectToInstance(command, [name: 'Grails', version: '8'])

        then:
        command.name == 'Grails'
        command.version == null
    }

    void 'test a subclass of a whitelisted class is bound by the whitelist it inherits'() {
        given:
        def command = new SubclassOfWhitelistedCommand()

        when:
        DataBindingUtils.bindObjectToInstance(command, [name: 'Grails', version: '8'])

        then: 'the whitelist its superclass declares describes its eligible properties, as if it had been compiled against it'
        command.name == 'Grails'
        command.version == null
    }

    void 'test a class with binding rules compiled apart from any controller is bound by them'() {
        expect: 'a class compiled with no controller that binds it in sight got its whitelist fields, and the record, all the same'
        RecordedCommand.declaredFields*.name.contains(DefaultASTDatabindingHelper.LEGACY_DATABINDING_WHITELIST)
        RecordedCommand.declaredFields*.name.contains(DefaultASTDatabindingHelper.DEFAULT_DATABINDING_WHITELIST)
        RecordedCommand.getAnnotation(GeneratedDatabindingWhiteList) != null

        when:
        def command = new RecordedCommand()
        DataBindingUtils.bindObjectToInstance(command, [name: 'Grails', version: '8', secret: 'submitted', note: 'Note'])

        then: 'what the class declares transient or bindable: false is not bound'
        command.name == 'Grails'
        command.note == 'Note'
        command.version == null
        command.secret == null

        and: 'the include list of the type is what its rules allow'
        BindingIncludeLists.propertyNames(RecordedCommand) as Set == ['name', 'note'] as Set

        and: 'a subclass that only inherits those rules is bound by them too, with its own properties'
        BindingIncludeLists.propertyNames(SubclassOfRecordedCommand) as Set == ['name', 'note', 'extra'] as Set
    }

    void 'test under deny by default a class compiled apart from any controller binds only what it constrains bindable: true'() {
        given:
        def originalConfig = Holders.config
        Holders.grailsApplication = null
        Holders.setConfig(new PropertySourcesConfig([(Settings.DATABINDING_DENY_BY_DEFAULT): true]))
        DataBindingUtils.clearBindingCaches()

        when:
        def command = new RecordedCommand()
        DataBindingUtils.bindObjectToInstance(command, [name: 'Grails', version: '8', secret: 'submitted', note: 'Note'])

        then:
        BindingIncludeLists.propertyNames(RecordedCommand) == ['note']
        command.note == 'Note'
        command.name == null
        command.version == null
        command.secret == null

        cleanup:
        DataBindingUtils.clearBindingCaches()
        Holders.setConfig(originalConfig)
    }

    void 'test a proxy is bound with the whitelist of the class it stands for'() {
        given: 'an application whose datastore generates a proxy as a subclass of the class it stands for'
        def mappingContext = new KeyValueMappingContext('test')
        mappingContext.proxyFactory = Stub(ProxyFactory) {
            isProxy(_ as ProxyOfWhitelistedCommand) >> true
            unwrap(_ as ProxyOfWhitelistedCommand) >> new WhitelistedCommand()
        }
        def application = new DefaultGrailsApplication()
        application.mappingContext = mappingContext
        Holders.setGrailsApplication(application)

        and:
        def proxy = new ProxyOfWhitelistedCommand()
        def subclass = new SubclassOfWhitelistedCommand()

        when:
        DataBindingUtils.bindObjectToInstance(proxy, [name: 'Grails', version: '8'])
        DataBindingUtils.bindObjectToInstance(subclass, [name: 'Grails', version: '8'])

        then: 'the proxy binds as the class it stands for does'
        proxy.name == 'Grails'
        proxy.version == null

        and: 'a subclass that is not a proxy is bound by the whitelist it inherits too'
        subclass.name == 'Grails'
        subclass.version == null
    }

    void 'test binding before GORM has initialized the mapping context'() {
        given: 'an application whose mapping context is only a placeholder until GORM initializes'
        Holders.setGrailsApplication(new DefaultGrailsApplication())
        def command = new WhitelistedCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(command, [name: 'Grails', version: '8'])

        then:
        bindingResult == null
        command.name == 'Grails'
        command.version == null
    }

    void 'test the include list of a type is the one its instances are bound with'() {
        expect:
        BindingIncludeLists.propertyNames(WhitelistedCommand) == ['name']
        BindingIncludeLists.propertyNames(SubclassOfWhitelistedCommand) == ['name']

        and: 'a type that declares none is not restricted'
        BindingIncludeLists.propertyNames(NoWhitelistCommand) == null

        and: 'it is read from the class, so a type without a no-argument constructor has one too'
        BindingIncludeLists.propertyNames(UncreatableCommand) == ['name']
    }

    void 'test the include list of a type is read without creating an instance of it'() {
        given:
        CountedCommand.created = 0

        when:
        def names = BindingIncludeLists.propertyNames(CountedCommand)

        then:
        names == ['name']
        CountedCommand.created == 0
    }

    void 'test binding a collection'() {
        given:
        def collectionBindingSource = Stub(CollectionDataBindingSource) {
            getDataBindingSources() >> [
                    new SimpleMapDataBindingSource([name: 'Grails', version: '8']),
                    new SimpleMapDataBindingSource([name: 'Groovy', version: '5'])
            ]
        }
        def commands = []

        when:
        DataBindingUtils.bindToCollection(NoWhitelistCommand, commands, collectionBindingSource)

        then:
        commands.size() == 2
        commands[0].name == 'Grails'
        commands[0].version == '8'
        commands[1].name == 'Groovy'
        commands[1].version == '5'
    }

    void 'test the beans of the current application context are used after the context is replaced'() {
        given:
        def firstRegistry = new DefaultDataBindingSourceRegistry()
        def firstResolver = Stub(MimeTypeResolver)
        def firstContext = createContext([
                (DataBindingSourceRegistry.BEAN_NAME): firstRegistry,
                (MimeTypeResolver.BEAN_NAME): firstResolver
        ])

        and:
        def secondRegistry = new DefaultDataBindingSourceRegistry()
        def secondResolver = Stub(MimeTypeResolver)
        def secondContext = createContext([
                (DataBindingSourceRegistry.BEAN_NAME): secondRegistry,
                (MimeTypeResolver.BEAN_NAME): secondResolver
        ])

        and:
        ApplicationContext mainContext = firstContext
        def application = Stub(GrailsApplication) {
            getMainContext() >> { mainContext }
        }

        expect: 'the beans of the first context are used'
        DataBindingUtils.getDataBindingSourceRegistry(application).is(firstRegistry)
        DataBindingUtils.getDataBindingSourceRegistry(application).is(firstRegistry)
        DataBindingUtils.getMimeTypeResolver(application).is(firstResolver)

        when: 'the application context is replaced'
        mainContext = secondContext

        then: 'the beans of the new context are used'
        DataBindingUtils.getDataBindingSourceRegistry(application).is(secondRegistry)
        DataBindingUtils.getMimeTypeResolver(application).is(secondResolver)

        when: 'the original context is used again'
        mainContext = firstContext

        then:
        DataBindingUtils.getDataBindingSourceRegistry(application).is(firstRegistry)
        DataBindingUtils.getMimeTypeResolver(application).is(firstResolver)

        cleanup:
        firstContext.close()
        secondContext.close()
    }

    void 'test a bean registered after a lookup found nothing is still picked up'() {
        given: 'a context which does not hold the resolver yet'
        def context = createContext([:])
        def application = Stub(GrailsApplication) {
            getMainContext() >> context
        }

        expect: 'the lookup reports that there is no resolver'
        DataBindingUtils.getMimeTypeResolver(application) == null

        when: 'the bean is registered into that same context afterwards'
        def resolver = Stub(MimeTypeResolver)
        context.beanFactory.registerSingleton(MimeTypeResolver.BEAN_NAME, resolver)

        then: 'the next lookup finds it, rather than returning a remembered miss for the life of the context'
        DataBindingUtils.getMimeTypeResolver(application).is(resolver)

        and: 'and it is then held, so the context is not searched again'
        DataBindingUtils.getMimeTypeResolver(application).is(resolver)

        cleanup:
        context.close()
    }

    void 'test the data binder of the current application context is used after the context is replaced'() {
        given:
        def firstBinder = Mock(DataBinder)
        def firstContext = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): firstBinder])
        def secondBinder = Mock(DataBinder)
        def secondContext = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): secondBinder])

        and:
        ApplicationContext mainContext = firstContext
        def application = Stub(GrailsApplication) {
            getMainContext() >> { mainContext }
            getMappingContext() >> Stub(MappingContext)
        }
        Holders.setGrailsApplication(application)

        when:
        DataBindingUtils.bindObjectToInstance(new NoWhitelistCommand(), [name: 'Grails'])

        then:
        1 * firstBinder.bind(_, _, _, _, _)
        0 * secondBinder.bind(_, _, _, _, _)

        when: 'the application context is replaced'
        mainContext = secondContext
        DataBindingUtils.bindObjectToInstance(new NoWhitelistCommand(), [name: 'Grails'])

        then: 'the binder of the new context is used'
        1 * secondBinder.bind(_, _, _, _, _)
        0 * firstBinder.bind(_, _, _, _, _)

        cleanup:
        firstContext.close()
        secondContext.close()
    }

    void 'test indexed binding error on a target without an errors property returns a BindingResult'() {
        given:
        def target = new PlainIndexedCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(
                target, ['amounts[0]': 'abc', note: 'saved'], ['amounts', 'note'], [], null)

        then:
        bindingResult != null
        bindingResult.hasFieldErrors('amounts[0]')
        target.note == 'saved'
    }

    void 'test indexed binding error on a target with an errors property records a field error and continues binding'() {
        given:
        def target = new ErrorAwareIndexedCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(
                target, ['amounts[0]': 'abc', note: 'saved'], ['amounts', 'note'], [], null)

        then:
        bindingResult == null
        target.errors != null
        target.errors.hasFieldErrors('amounts[0]')
        target.note == 'saved'
    }

    void 'test nested plain bean indexed binding error propagates to a validation-aware parent with nested property path'() {
        given:
        def parent = new ErrorAwareParentCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(
                parent,
                [child: ['amounts[0]': 'abc', note: 'saved']],
                ['child.amounts', 'child.note'],
                [],
                null)

        then:
        bindingResult == null
        parent.child.note == 'saved'
        parent.errors != null
        parent.errors.hasErrors()
        parent.errors.hasFieldErrors('child.amounts[0]')
    }

    void 'test nested plain bean indexed binding error propagates to a plain parent BindingResult'() {
        given:
        def parent = new PlainParentCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(
                parent,
                [child: ['amounts[0]': 'abc', note: 'saved']],
                ['child.amounts', 'child.note'],
                [],
                null)

        then:
        parent.child.note == 'saved'
        bindingResult != null
        bindingResult.hasFieldErrors('child.amounts[0]')
    }

    void 'test nested plain bean in a collection propagates indexed binding error with indexed path'() {
        given:
        def parent = new ErrorAwareParentCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(
                parent,
                ['children[0]': ['amounts[0]': 'abc', note: 'saved']],
                ['children.amounts', 'children.note'],
                [],
                null)

        then:
        bindingResult == null
        parent.children[0].note == 'saved'
        parent.errors != null
        parent.errors.hasFieldErrors('children[0].amounts[0]')
    }

    void 'test custom GrailsWebDataBinder five-argument bind override runs for targets with and without errors property'() {
        given:
        def fiveArgInvocations = []
        def customBinder = new GrailsWebDataBinder(null) {
            @Override
            void bind(obj, DataBindingSource source, String filter, List whiteList, List blackList) {
                fiveArgInvocations << obj.getClass().simpleName
                super.bind(obj, source, filter, whiteList, blackList)
            }
        }
        def context = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): customBinder])
        def application = Stub(GrailsApplication) {
            getMainContext() >> context
            getMappingContext() >> Stub(MappingContext)
        }
        Holders.setGrailsApplication(application)
        def plainTarget = new PlainIndexedCommand()
        def errorAwareTarget = new ErrorAwareIndexedCommand()

        when:
        def plainResult = DataBindingUtils.bindObjectToInstance(
                plainTarget, ['amounts[0]': 'abc', note: 'plain'], ['amounts', 'note'], [], null)
        def errorAwareResult = DataBindingUtils.bindObjectToInstance(
                errorAwareTarget, ['amounts[0]': 'abc', note: 'aware'], ['amounts', 'note'], [], null)

        then:
        fiveArgInvocations == ['PlainIndexedCommand', 'ErrorAwareIndexedCommand']
        plainResult != null
        plainResult.hasFieldErrors('amounts[0]')
        plainTarget.note == 'plain'
        errorAwareResult == null
        errorAwareTarget.errors.hasFieldErrors('amounts[0]')
        errorAwareTarget.note == 'aware'

        cleanup:
        context.close()
    }

    void 'test resolving nested error codes for staged collection elements does not duplicate list items'() {
        given:
        def parent = new PlainChildListParentCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(
                parent,
                [children: [[amount: 'abc', note: 'saved']]],
                ['children.amount', 'children.note'],
                [],
                null)

        then:
        parent.children.size() == 1
        parent.children[0].note == 'saved'
        parent.children[0].amount == null
        bindingResult != null
        bindingResult.hasFieldErrors('children[0].amount')
    }

    void 'test independent reentrant bind inside a listener does not contaminate outer binding result'() {
        given:
        def childResult = null
        def binder = new GrailsWebDataBinder(null)
        binder.listeners << new DataBindingListenerAdapter() {
            @Override
            boolean supports(Class<?> clazz) {
                clazz == ErrorAwareParentCommand
            }

            @Override
            Boolean beforeBinding(Object target, Object errors) {
                childResult = DataBindingUtils.bindObjectToInstance(
                        new PlainChildCommand(), [amount: 'abc'], ['amount'], [], null)
                true
            }
        }
        def context = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): binder])
        def application = Stub(GrailsApplication) {
            getMainContext() >> context
            getMappingContext() >> Stub(MappingContext)
        }
        Holders.setGrailsApplication(application)
        def parent = new ErrorAwareParentCommand()

        when:
        def parentResult = DataBindingUtils.bindObjectToInstance(
                parent, [note: 'saved'], ['note'], [], null)

        then:
        parent.note == 'saved'
        parentResult == null
        parent.errors == null || !parent.errors.hasErrors()
        childResult != null
        childResult.hasFieldErrors('amount')

        cleanup:
        context.close()
    }

    void 'test independent reentrant two-arg bind inside a property listener or converter does not contaminate outer result'() {
        given:
        def binder = new GrailsWebDataBinder(null)
        def listenerChild = new PlainChildCommand()
        def converterChild = new PlainChildCommand()
        binder.listeners << new DataBindingListenerAdapter() {
            @Override
            boolean supports(Class<?> clazz) {
                clazz == ErrorAwareParentCommand
            }

            @Override
            Boolean beforeBinding(Object target, String propertyName, Object value, Object errors) {
                if (propertyName == 'note') {
                    binder.bind(listenerChild, new SimpleMapDataBindingSource([amount: 'abc']))
                }
                true
            }
        }
        binder.registerConverter(new ValueConverter() {
            @Override
            boolean canConvert(Object value) {
                value instanceof String && value == 'trigger-converter'
            }

            @Override
            Object convert(Object value) {
                binder.bind(converterChild, new SimpleMapDataBindingSource([amount: 'xyz']))
                42.5G
            }

            @Override
            Class<?> getTargetType() {
                BigDecimal
            }
        })
        def context = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): binder])
        def application = Stub(GrailsApplication) {
            getMainContext() >> context
            getMappingContext() >> Stub(MappingContext)
        }
        Holders.setGrailsApplication(application)
        def parent = new ErrorAwareParentCommand()

        when:
        def parentResult = DataBindingUtils.bindObjectToInstance(
                parent, [note: 'saved', amount: 'trigger-converter'], ['note', 'amount'], [], null)

        then:
        parent.note == 'saved'
        parent.amount == 42.5G
        parentResult == null
        parent.errors == null || !parent.errors.hasErrors()
        listenerChild.amount == null
        converterChild.amount == null

        cleanup:
        context.close()
    }

    void 'test failed indexed conversion does not auto-grow a blank list element'() {
        given:
        def parent = new PlainChildListParentCommand()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(
                parent,
                ['children[0]': 'oops', note: 'saved'],
                ['children', 'note'],
                [],
                null)

        then:
        parent.children.isEmpty()
        parent.note == 'saved'
        bindingResult != null
        bindingResult.hasFieldErrors('children[0]')
    }

    void 'test custom GrailsWebDataBinder six-argument bind override runs for direct and nested short bind overloads'() {
        given:
        def customBinder = new GrailsWebDataBinder(null) {
            @Override
            void bind(object, DataBindingSource source, String filter, List whiteList, List blackList, DataBindingListener listener) {
                List effectiveBlackList = blackList != null ? new ArrayList(blackList) : []
                if (object instanceof WhitelistedChildCommand) {
                    effectiveBlackList << 'note'
                }
                super.bind(object, source, filter, whiteList, effectiveBlackList, listener)
            }
        }
        def context = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): customBinder])
        def application = Stub(GrailsApplication) {
            getMainContext() >> context
            getMappingContext() >> Stub(MappingContext)
        }
        Holders.setGrailsApplication(application)
        def directChild = new WhitelistedChildCommand(note: 'original')
        def parent = new WhitelistedChildParentCommand(child: new WhitelistedChildCommand(note: 'original'))

        when:
        customBinder.bind(directChild, new SimpleMapDataBindingSource([note: 'changed', amount: '10']))
        DataBindingUtils.bindObjectToInstance(
                parent,
                [child: [note: 'changed', amount: '12.5']],
                ['child.note', 'child.amount'],
                [],
                null)

        then:
        directChild.note == 'original'
        directChild.amount == 10
        parent.child.note == 'original'
        parent.child.amount == 12.5

        cleanup:
        context.close()
    }

    void 'test independent short bind inside a six-argument subclass override does not contaminate parent'() {
        given:
        def auxBefore = new WhitelistedChildCommand()
        def auxAfter = new WhitelistedChildCommand()
        def customBinder = new GrailsWebDataBinder(null) {
            @Override
            void bind(object, DataBindingSource source, String filter, List whiteList, List blackList, DataBindingListener listener) {
                if (object instanceof WhitelistedChildCommand && !object.is(auxBefore) && !object.is(auxAfter)) {
                    bind(auxBefore, new SimpleMapDataBindingSource([amount: 'bad-before']))
                    super.bind(object, source, filter, whiteList, blackList, listener)
                    bind(auxAfter, new SimpleMapDataBindingSource([amount: 'bad-after']))
                    return
                }
                super.bind(object, source, filter, whiteList, blackList, listener)
            }
        }
        def context = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): customBinder])
        def application = Stub(GrailsApplication) {
            getMainContext() >> context
            getMappingContext() >> Stub(MappingContext)
        }
        Holders.setGrailsApplication(application)
        def parent = new ErrorAwareWhitelistedChildParentCommand(child: new WhitelistedChildCommand())

        when:
        def result = DataBindingUtils.bindObjectToInstance(
                parent,
                [child: [amount: '42']],
                ['child.amount'],
                [],
                null)

        then:
        parent.child.amount == 42
        result == null
        parent.errors == null || !parent.errors.hasErrors()
        auxBefore.amount == null
        auxAfter.amount == null

        cleanup:
        context.close()
    }

    void 'test quoted map key indexed conversion failure is stored under canonical field name'() {
        given:
        def command = new ErrorAwareMapCommand()

        when:
        DataBindingUtils.bindObjectToInstance(command, ["amounts['a']": 'abc'], ['amounts'], [], null)

        then:
        command.amounts['a'] == 7
        command.errors != null
        command.errors.getFieldError('amounts[a]')?.bindingFailure
        command.errors.getFieldError("amounts['a']")?.bindingFailure
        command.errors.getFieldError('amounts[a]').field == 'amounts[a]'
    }

    void 'test indexed conversion failure on an error-aware child propagates to an error-aware parent while keeping child error'() {
        given:
        def parent = new ErrorAwareChildParentCommand(child: new ErrorAwareIndexedChildCommand())

        when:
        DataBindingUtils.bindObjectToInstance(parent, [child: ['counts[0]': 'abc']], ['child.counts'], [], null)

        then:
        parent.errors != null
        parent.errors.getFieldError('child.counts[0]')?.bindingFailure
        parent.child.errors != null
        parent.child.errors.getFieldError('counts[0]')?.bindingFailure
    }

    void 'test resolving binding error codes does not auto-grow through a cached nested BeanWrapper'() {
        given:
        def binder = new GrailsWebDataBinder(null)
        binder.listeners << new DataBindingListenerAdapter() {
            @Override
            boolean supports(Class<?> clazz) {
                clazz == CachedAccessorParentCommand
            }

            @Override
            Boolean beforeBinding(Object target, Object errors) {
                if (errors instanceof BindingResult) {
                    // Prime a cached nested BeanWrapper on child with default autoGrowNestedPaths = true
                    ((BindingResult) errors).getFieldValue('child.note')
                }
                true
            }
        }
        def context = createContext([(DataBindingUtils.DATA_BINDER_BEAN_NAME): binder])
        def application = Stub(GrailsApplication) {
            getMainContext() >> context
            getMappingContext() >> Stub(MappingContext)
        }
        Holders.setGrailsApplication(application)
        def parent = new CachedAccessorParentCommand(child: new DateListChildCommand(note: 'init'))

        when:
        DataBindingUtils.bindObjectToInstance(parent, [child: ['dates[0]': 'abc']], ['child.dates'], [], null)

        then:
        parent.child.dates.isEmpty()
        parent.errors != null
        parent.errors.hasFieldErrors('child.dates[0]')
        parent.errors.getFieldError('child.dates[0]').code == 'typeMismatch'

        cleanup:
        context.close()
    }

    void 'test direct GrailsWebDataBinder bind on plain bean rethrows indexed conversion failure without accessible error destination'() {
        given:
        def binder = new GrailsWebDataBinder(null)
        def plain = new PlainIndexedCommand()

        when:
        binder.bind(plain, new SimpleMapDataBindingSource(['amounts[0]': 'abc', note: 'saved']), ['amounts', 'note'])

        then:
        Exception e = thrown(Exception)
        e instanceof NumberFormatException || e.cause instanceof NumberFormatException
    }

    void 'test direct GrailsWebDataBinder bind on error-aware parent with nested plain bean captures and propagates indexed conversion failure'() {
        given:
        def binder = new GrailsWebDataBinder(null)
        def parent = new ErrorAwareParentCommand()

        when:
        binder.bind(parent, new SimpleMapDataBindingSource([child: ['amounts[0]': 'abc', note: 'saved']]), ['child.amounts', 'child.note'])

        then:
        noExceptionThrown()
        parent.child.note == 'saved'
        parent.errors != null
        parent.errors.hasFieldErrors('child.amounts[0]')
    }

    void 'test direct GrailsWebDataBinder bind on plain bean with external listener captures indexed conversion failure'() {
        given:
        def binder = new GrailsWebDataBinder(null)
        def plain = new PlainIndexedCommand()
        def reportedErrors = []
        def listener = new DataBindingListenerAdapter() {
            @Override
            void bindingError(BindingError error, Object errors) {
                reportedErrors << error
            }
        }

        when:
        binder.bind(plain, new SimpleMapDataBindingSource(['amounts[0]': 'abc', note: 'saved']), listener)

        then:
        noExceptionThrown()
        reportedErrors.size() == 1
        reportedErrors[0].propertyName == 'amounts[0]'
        reportedErrors[0].rejectedValue == 'abc'
    }

    private static StaticApplicationContext createContext(Map<String, Object> beans) {
        def context = new StaticApplicationContext()
        context.refresh()
        beans.each { String beanName, Object bean ->
            context.beanFactory.registerSingleton(beanName, bean)
        }
        return context
    }
}

class NoWhitelistCommand {

    String name
    String version
}

class MutableWhitelistCommand {

    public static Object $defaultDatabindingWhiteList = 'not a list'

    String name
    String version
}

class WhitelistedCommand {

    public static final List $defaultDatabindingWhiteList = ['name']

    String name
    String version
}

class SubclassOfWhitelistedCommand extends WhitelistedCommand {
}

// Compiled with no controller that binds it in sight, as a command object in a plugin is: Grails generates its
// whitelist fields from the rules it declares all the same.
class RecordedCommand {

    String name
    String version
    String secret
    String note

    static transients = ['secret']
    static constraints = {
        version bindable: false
        note bindable: true
    }
}

class SubclassOfRecordedCommand extends RecordedCommand {

    String extra
}

// Stands for the subclass a datastore generates at runtime to proxy an instance of the class it extends.
class ProxyOfWhitelistedCommand extends WhitelistedCommand {
}

class CountedCommand {

    public static final List $defaultDatabindingWhiteList = ['name']

    static int created

    String name

    CountedCommand() {
        created++
    }
}

class UncreatableCommand {

    public static final List $defaultDatabindingWhiteList = ['name']

    String name

    UncreatableCommand(String name) {
        this.name = name
    }
}

class PlainIndexedCommand {

    List<BigDecimal> amounts
    String note
}

class ErrorAwareIndexedCommand {

    Errors errors
    List<BigDecimal> amounts
    String note
}

class ErrorAwareParentCommand {

    Errors errors
    String note
    BigDecimal amount
    PlainIndexedCommand child
    List<PlainIndexedCommand> children
}

class PlainParentCommand {

    PlainIndexedCommand child
}

class PlainChildCommand {

    BigDecimal amount
    String note
}

class PlainChildListParentCommand {

    List<PlainChildCommand> children = []
    String note
}

class WhitelistedChildCommand {

    BigDecimal amount
    String note

    static constraints = {
        amount bindable: true
        note bindable: true
    }
}

class WhitelistedChildParentCommand {

    WhitelistedChildCommand child
}

class ErrorAwareWhitelistedChildParentCommand {

    Errors errors
    WhitelistedChildCommand child
}

class ErrorAwareMapCommand {

    Errors errors
    Map<String, Integer> amounts = [a: 7]
}

class ErrorAwareIndexedChildCommand {

    Errors errors
    List<Integer> counts = []
}

class ErrorAwareChildParentCommand {

    Errors errors
    ErrorAwareIndexedChildCommand child
}

class DateListChildCommand {

    List<Date> dates = []
    String note
}

class CachedAccessorParentCommand {

    Errors errors
    DateListChildCommand child
}
