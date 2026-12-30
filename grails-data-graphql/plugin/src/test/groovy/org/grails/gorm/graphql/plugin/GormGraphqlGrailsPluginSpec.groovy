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
package org.grails.gorm.graphql.plugin

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier

import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor
import org.springframework.context.support.GenericApplicationContext
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

import graphql.ErrorType
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.Scalars
import graphql.execution.ValueUnboxer
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.DocumentAndVariables
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.preparsed.PreparsedDocumentProvider
import graphql.schema.DataFetcher
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLFieldsContainer
import graphql.schema.GraphQLObjectType
import graphql.schema.GraphQLSchema
import graphql.schema.visibility.BlockedFields
import graphql.schema.visibility.DefaultGraphqlFieldVisibility
import graphql.schema.visibility.GraphqlFieldVisibility
import org.apache.grails.datamapping.core.querytail.QueryTailRecord
import org.apache.grails.datamapping.core.querytail.QueryTailRequestAttribution
import org.apache.grails.datastore.core.querytail.QueryTailSettings
import org.grails.gorm.graphql.types.DefaultGraphQLTypeManager

import spock.lang.Specification
import spock.lang.Unroll

class GormGraphqlGrailsPluginSpec extends Specification {

    void "beanRegistrar registers the graphql beans"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()

        when:
        applyRegistrar(beanFactory, new StandardEnvironment())

        then:
        ['grailsGraphQLConfiguration', 'graphQLContextBuilder', 'graphQLDataBinder', 'graphQLCodeRegistry',
         'graphQLErrorsResponseHandler', 'graphQLEntityNamingConvention', 'graphQLDomainPropertyManager',
         'graphQLPaginationResponseHandler', 'graphQLTypeManager', 'graphQLDataBinderManager',
         'graphQLDeleteResponseHandler', 'graphQLDataFetcherManager', 'graphQLInterceptorManager',
         'graphQLServiceManager', 'graphQLSchemaGenerator', 'graphQLSchema', 'graphQLPreparsedDocumentProvider',
         'graphQLBuilder', 'graphQL']
                .every { String beanName -> beanFactory.containsBeanDefinition(beanName) }
    }

    void "only the configuration bean is registered when graphql is disabled"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(
                new MapPropertySource('test', ['grails.gorm.graphql.enabled': 'false']))

        when:
        applyRegistrar(beanFactory, environment)

        then:
        beanFactory.containsBeanDefinition('grailsGraphQLConfiguration')
        beanFactory.beanDefinitionCount == 1
    }

    void "the type manager is assembled from the registered collaborators"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        applyRegistrar(beanFactory, new StandardEnvironment())
        beanFactory.registerSingleton('messageSource', new StaticMessageSource())

        when:
        def typeManager = beanFactory.getBean('graphQLTypeManager', DefaultGraphQLTypeManager)

        then:
        typeManager.codeRegistry.is(beanFactory.getBean('graphQLCodeRegistry', GraphQLCodeRegistry.Builder))
    }

    void "the GraphQL the plugin builds counts statements under each operation only while statements are captured: #setting"() {
        given: 'a schema whose one field answers with the page a statement its fetcher ran would count under'
        def beanFactory = new DefaultListableBeanFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('test', settings))
        applyRegistrar(beanFactory, environment)
        beanFactory.removeBeanDefinition('graphQLSchema')
        beanFactory.registerSingleton('graphQLSchema', pageSchema())
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest('POST', '/graphql')))

        when:
        ExecutionResult result = beanFactory.getBean('graphQL', GraphQL).execute('query Probe { page }')

        then:
        result.errors.empty
        result.data.page == page

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        setting    | settings                                         || page
        'enabled'  | [(QueryTailSettings.SETTING_ENABLED): 'true']  || 'POST /? (query Probe)'
        'disabled' | [(QueryTailSettings.SETTING_ENABLED): 'false'] || null
        'absent'   | [:]                                              || null
    }

    @Unroll
    void "the GraphQL the plugin builds parses three documents, each sent twice, #parses times with #settings"() {
        given:
        ParseCounter parsed = new ParseCounter()
        GenericApplicationContext context = applicationContext(settings, pageSchema())
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)

        when: 'each is sent again after the others'
        List<ExecutionResult> results = ['A', 'B', 'C', 'A', 'B', 'C'].collect { graphQL.execute("query ${it} { page }".toString()) }

        then:
        results.every { it.errors.empty && it.dataPresent }
        parsed.count == parses

        cleanup:
        context.close()

        where:
        settings                                                                                               | parses
        [:]                                                                                                    | 3
        ['grails.gorm.graphql.documentCache.maxSize': '3']                                                     | 3
        ['grails.gorm.graphql.document-cache.max-size': '2']                                                   | 6
        ['grails.gorm.graphql.documentCache.maxSize': '0']                                                     | 6
        ['grails.gorm.graphql.documentCache.maxSize': '-1']                                                    | 6
        ['grails.gorm.graphql.documentCache.enabled': 'true']                                                  | 3
        ['grails.gorm.graphql.documentCache.enabled': 'false']                                                 | 6
        ['grails.gorm.graphql.documentCache.enabled': 'false', 'grails.gorm.graphql.documentCache.maxSize': 3] | 6
        [(QueryTailSettings.SETTING_ENABLED): 'true']                                                          | 3
    }

    void "a field is hidden from one request and visible to another for the same document by default, #given"() {
        given:
        GenericApplicationContext context = applicationContext([:], schema)
        GraphQL graphQL = context.getBean('graphQL', GraphQL).transform(transformation)
        String query = '{ page }'

        when:
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()))
        ExecutionResult hidden = graphQL.execute(ExecutionInput.newExecutionInput(query).locale(Locale.ENGLISH).build())

        then:
        hidden.errors*.errorType == [ErrorType.ValidationError]
        !hidden.dataPresent

        when:
        def reader = new MockHttpServletRequest()
        reader.addUserRole('reader')
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reader))
        ExecutionResult visible = graphQL.execute(ExecutionInput.newExecutionInput(query).locale(Locale.ENGLISH).build())

        then:
        visible.errors.empty
        visible.data.containsKey('page')

        when:
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()))
        ExecutionResult hiddenAgain = graphQL.execute(ExecutionInput.newExecutionInput(query).locale(Locale.ENGLISH).build())

        then:
        hiddenAgain.errors*.errorType == [ErrorType.ValidationError]
        !hiddenAgain.dataPresent

        cleanup:
        RequestContextHolder.resetRequestAttributes()
        context?.close()

        where:
        given                                       | schema                         | transformation
        'by the schema of the application'          | pageSchema(readerVisibility()) | { }
        'by a schema the GraphQL is transformed to' | pageSchema()                   | { it.schema(pageSchema(readerVisibility())) }
    }

    /**
     * @return a visibility that hides the field {@code page} from a request without the role {@code reader}
     */
    private static GraphqlFieldVisibility readerVisibility() {
        new DefaultGraphqlFieldVisibility() {
            @Override
            GraphQLFieldDefinition getFieldDefinition(GraphQLFieldsContainer container, String name) {
                if (name == 'page' && !RequestContextHolder.currentRequestAttributes().request.isUserInRole('reader')) {
                    return null
                }
                super.getFieldDefinition(container, name)
            }
        }
    }

    void "custom field visibility caches documents only with explicit opt-in under #settings"() {
        given:
        ParseCounter parsed = new ParseCounter()
        def visibility = BlockedFields.newBlock().addPattern('Query[.]other').build()
        GenericApplicationContext context = applicationContext(settings, pageSchema(visibility))
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)

        expect:
        graphQL.execute('{ page }').errors.empty
        graphQL.execute('{ page }').errors.empty
        parsed.count == parses

        cleanup:
        context.close()

        where:
        settings                                              | parses
        [:]                                                   | 2
        ['grails.gorm.graphql.documentCache.enabled': 'true']  | 1
        ['grails.gorm.graphql.documentCache.enabled': 'false'] | 2
    }

    void "the documents come from the provider an application registers in place of the one of the plugin"() {
        given:
        List<String> asked = []
        GenericApplicationContext context = applicationContext([:], pageSchema()) { GenericApplicationContext application ->
            application.removeBeanDefinition('graphQLPreparsedDocumentProvider')
            application.registerBean('graphQLPreparsedDocumentProvider', PreparsedDocumentProvider, {
                { input, parseAndValidate ->
                    asked << input.query
                    CompletableFuture.completedFuture(parseAndValidate.apply(input))
                } as PreparsedDocumentProvider
            } as Supplier<PreparsedDocumentProvider>)
        }

        when:
        ExecutionResult result = context.getBean('graphQL', GraphQL).execute('{ page }')

        then:
        result.errors.empty
        asked == ['{ page }']

        cleanup:
        context.close()
    }

    @Unroll
    void "an instrumentation of the application that changes documents applies to #applied with #settings"() {
        given: 'one that skips what the client does not'
        Instrumentation skipping = new SkippingInstrumentation()
        GenericApplicationContext context = applicationContext(settings, pageSchema()) { GenericApplicationContext application ->
            instrumentBuilder(application, instrumentation(skipping))
        }
        GraphQL graphQL = context.getBean('graphQL', GraphQL)
        ExecutionInput input = ExecutionInput.newExecutionInput('query Page($skip: Boolean!) { page @skip(if: $skip) }')
                .variables([skip: false]).build()

        when:
        List<ExecutionResult> results = (1..3).collect { graphQL.execute(input) }

        then:
        results.every { it.errors.empty }
        results.collect { it.data.containsKey('page') } == answersPage

        cleanup:
        context.close()

        where:
        settings                                               | instrumentation                                                                | answersPage           | applied
        [:]                                                    | { it }                                                                         | [false, false, false] | 'every request'
        [:]                                                    | { new ChainedInstrumentation(SimplePerformantInstrumentation.INSTANCE, it) }   | [false, false, false] | 'every request when chained'
        [(QueryTailSettings.SETTING_ENABLED): 'true']          | { it }                                                                         | [false, false, false] | 'every request while statements are captured'
        ['grails.gorm.graphql.documentCache.enabled': 'false'] | { it }                                                                         | [false, false, false] | 'every request'
        ['grails.gorm.graphql.documentCache.enabled': 'true']  | { it }                                                                         | [false, true, true]   | 'the first request only'
    }

    @Unroll
    void "an instrumentation bean of the application keeps documents from being cached by default, and is not created for it: #settings"() {
        given:
        ParseCounter parsed = new ParseCounter()
        boolean created = false
        GenericApplicationContext context = applicationContext(settings, pageSchema()) { GenericApplicationContext application ->
            application.registerBean('auditing', SkippingInstrumentation, { created = true; new SkippingInstrumentation() } as Supplier<SkippingInstrumentation>,
                    { it.lazyInit = true } as BeanDefinitionCustomizer)
        }
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)

        expect:
        (1..3).every { graphQL.execute('{ page }').errors.empty }
        parsed.count == parses
        !created

        cleanup:
        context.close()

        where:
        settings                                              | parses
        [:]                                                   | 3
        ['grails.gorm.graphql.documentCache.enabled': 'true'] | 1
    }

    @Unroll
    void "the GraphQL the plugin builds keeps the value unboxer and the manual data loader dispatch of its builder #given"() {
        given: 'a field that answers with a value only the unboxer of the application can read'
        ValueUnboxer unboxer = { Object value -> value instanceof AtomicReference ? value.get() : value } as ValueUnboxer
        GraphQLSchema schema = pageSchema(DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY,
                { env -> new AtomicReference<>('unboxed') } as DataFetcher<Object>)
        GenericApplicationContext context = applicationContext(settings, schema) { GenericApplicationContext application ->
            customizeBuilder(application) { GraphQL.Builder builder ->
                builder.valueUnboxer(unboxer).doNotAutomaticallyDispatchDataLoader()
                if (instrumentation) {
                    builder.instrumentation(instrumentation)
                }
                builder
            }
        }

        when:
        GraphQL graphQL = context.getBean('graphQL', GraphQL)

        then:
        graphQL.valueUnboxer.is(unboxer)
        graphQL.doNotAutomaticallyDispatchDataLoader
        graphQL.execute('{ page }').data == [page: 'unboxed']

        cleanup:
        context.close()

        where:
        given                                                         | settings                                               | instrumentation
        'by default'                                                  | [:]                                                    | null
        'without a cache'                                             | ['grails.gorm.graphql.documentCache.enabled': 'false'] | null
        'when an instrumentation keeps documents from being cached'   | [:]                                                    | new SkippingInstrumentation()
        'while statements are captured'                               | [(QueryTailSettings.SETTING_ENABLED): 'true']          | null
        'while statements are captured, beside an instrumentation'    | [(QueryTailSettings.SETTING_ENABLED): 'true']          | new SkippingInstrumentation()
        'while statements are captured, without a cache'              | [(QueryTailSettings.SETTING_ENABLED): 'true', 'grails.gorm.graphql.documentCache.enabled': 'false'] | null
    }

    void "a cache the application registers itself is used whatever instrumentation it has"() {
        given:
        ParseCounter parsed = new ParseCounter()
        GenericApplicationContext context = applicationContext([:], pageSchema()) { GenericApplicationContext application ->
            application.removeBeanDefinition('graphQLPreparsedDocumentProvider')
            application.registerBean('graphQLPreparsedDocumentProvider', PreparsedDocumentProvider,
                    { new DefaultGraphQLPreparsedDocumentProvider(10) } as Supplier<PreparsedDocumentProvider>)
            instrumentBuilder(application, parsed)
        }
        GraphQL graphQL = context.getBean('graphQL', GraphQL)

        expect:
        (1..3).every { graphQL.execute('{ page }').errors.empty }
        parsed.count == 1

        cleanup:
        context.close()
    }

    @Unroll
    void "an application that supplies its own builder starts without a schema bean, with #settings"() {
        given: 'a schema bean that is null, as the one of an application without mapped entities is'
        GenericApplicationContext context = applicationContext(settings, null) { GenericApplicationContext application ->
            application.removeBeanDefinition('graphQLBuilder')
            application.registerBean('graphQLBuilder', GraphQL.Builder, { GraphQL.newGraphQL(pageSchema()) } as Supplier<GraphQL.Builder>)
        }

        expect:
        !context.beanFactory.containsSingleton('graphQLPreparsedDocumentProvider')
        context.getBean('graphQL', GraphQL).execute('{ page }').errors.empty

        and: 'the provider does not need the schema bean when it is asked for'
        context.getBean('graphQLPreparsedDocumentProvider', PreparsedDocumentProvider) != null

        cleanup:
        context.close()

        where:
        settings << [[:], ['grails.gorm.graphql.documentCache.enabled': 'true'], ['grails.gorm.graphql.documentCache.enabled': 'false']]
    }

    void "a builder of the application that asks for the provider of the plugin caches documents"() {
        given:
        ParseCounter parsed = new ParseCounter()
        GenericApplicationContext context = applicationContext([:], null) { GenericApplicationContext application ->
            application.removeBeanDefinition('graphQLBuilder')
            application.registerBean('graphQLBuilder', GraphQL.Builder, {
                GraphQL.newGraphQL(pageSchema())
                        .preparsedDocumentProvider(application.getBean('graphQLPreparsedDocumentProvider', PreparsedDocumentProvider))
            } as Supplier<GraphQL.Builder>)
        }
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)

        expect:
        (1..3).every { graphQL.execute('{ page }').errors.empty }
        parsed.count == 1

        cleanup:
        context.close()
    }

    /**
     * @return the GraphQL with its documents counted, before the instrumentation the plugin gave it
     */
    private static GraphQL counted(GraphQL graphQL, ParseCounter parsed) {
        graphQL.transform { it.instrumentation(new ChainedInstrumentation(parsed, graphQL.instrumentation)) }
    }

    private static void instrumentBuilder(GenericApplicationContext application, Instrumentation instrumentation) {
        customizeBuilder(application) { GraphQL.Builder builder -> builder.instrumentation(instrumentation) }
    }

    private static void customizeBuilder(GenericApplicationContext application, Closure<GraphQL.Builder> customizer) {
        application.beanFactory.addBeanPostProcessor(new BeanPostProcessor() {
            @Override
            Object postProcessAfterInitialization(Object bean, String beanName) {
                bean instanceof GraphQL.Builder ? customizer.call(bean) : bean
            }
        })
    }

    /**
     * @return an application context with the beans of the plugin, its configuration bound to the settings, and a
     * schema of one field
     */
    private static GenericApplicationContext applicationContext(Map<String, Object> settings, GraphQLSchema schema, Closure customizer = null) {
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('test', settings))
        ConfigurationPropertiesBindingPostProcessor.register(context)
        applyRegistrar(context.defaultListableBeanFactory, context.environment)
        // only the schema is not generated from entities, and what generates it is not needed
        context.beanDefinitionNames.findAll { it.startsWith('graphQL') && !(it in ['graphQLPreparsedDocumentProvider', 'graphQLBuilder', 'graphQL']) }
                .each { context.removeBeanDefinition(it) }
        context.registerBean('graphQLSchema', GraphQLSchema, { schema } as Supplier<GraphQLSchema>)
        customizer?.call(context)
        context.refresh()
        context
    }

    /**
     * @return a schema whose field {@code page} answers, unless it is given a fetcher, with the page of a statement run
     * where its fetcher runs
     */
    private static GraphQLSchema pageSchema(GraphqlFieldVisibility visibility = DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY,
            DataFetcher<?> page = { env -> new QueryTailRequestAttribution().attribute(new QueryTailRecord(sql: 'select 1')).page } as DataFetcher<String>) {
        GraphQLSchema.newSchema()
                .query(GraphQLObjectType.newObject().name('Query')
                        .field(GraphQLFieldDefinition.newFieldDefinition().name('page').type(Scalars.GraphQLString)))
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().fieldVisibility(visibility)
                        .dataFetcher(FieldCoordinates.coordinates('Query', 'page'), page).build())
                .build()
    }

    private static void applyRegistrar(DefaultListableBeanFactory beanFactory, ConfigurableEnvironment environment) {
        def registrar = new GormGraphqlGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, environment, registrar.getClass()).register(registrar)
    }

    /**
     * Executes every document with its variable {@code skip} set
     */
    private static class SkippingInstrumentation extends SimplePerformantInstrumentation {

        @Override
        DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables documentAndVariables,
                InstrumentationExecutionParameters parameters, InstrumentationState state) {
            documentAndVariables.transform { it.variables([skip: true]) }
        }
    }
}
