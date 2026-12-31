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

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZonedDateTime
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
import graphql.GraphQLContext
import graphql.Scalars
import graphql.execution.CoercedVariables
import graphql.execution.ValueUnboxer
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.DocumentAndVariables
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.preparsed.PreparsedDocumentProvider
import graphql.introspection.Introspection
import graphql.language.StringValue
import graphql.language.Value
import graphql.schema.Coercing
import graphql.schema.CoercingParseLiteralException
import graphql.schema.CoercingParseValueException
import graphql.schema.DataFetcher
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLArgument
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.GraphQLDirective
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLFieldsContainer
import graphql.schema.GraphQLInputObjectField
import graphql.schema.GraphQLInputObjectType
import graphql.schema.GraphQLList
import graphql.schema.GraphQLNonNull
import graphql.schema.GraphQLObjectType
import graphql.schema.GraphQLScalarType
import graphql.schema.GraphQLSchema
import graphql.schema.GraphQLTypeReference
import graphql.schema.visibility.BlockedFields
import graphql.schema.visibility.DefaultGraphqlFieldVisibility
import graphql.schema.visibility.GraphqlFieldVisibility
import org.apache.grails.datamapping.core.querytail.QueryTailRecord
import org.apache.grails.datamapping.core.querytail.QueryTailRequestAttribution
import org.apache.grails.datastore.core.querytail.QueryTailSettings
import org.grails.gorm.graphql.Schema
import org.grails.gorm.graphql.types.DefaultGraphQLTypeManager
import org.grails.gorm.graphql.types.scalars.coercing.DateCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.InstantCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.LocalDateCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.LocalDateTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.LocalTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.OffsetDateTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.OffsetTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.ZonedDateTimeCoercion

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

    @Unroll
    void "a literal a scalar no longer accepts is rejected by default when #document is sent again to a fetcher that #fetches"() {
        given:
        Set<String> catalog = ['tea', 'milk'] as Set
        GenericApplicationContext context = applicationContext([:], catalogSchema(catalog, fetcher))
        GraphQL graphQL = context.getBean('graphQL', GraphQL)
        // take the place of the default values of the variables, which are then coerced only to validate the document
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(document).variables([item: 'milk', line: [item: 'milk']])

        when:
        ExecutionResult sold = graphQL.execute(input.build())

        then:
        sold.errors.empty
        sold.data.values() as List == [10]

        when:
        catalog.remove('tea')
        ExecutionResult retired = graphQL.execute(input.build())

        then:
        !retired.errors.empty
        retired.errors.every { it.errorType == ErrorType.ValidationError }
        !retired.dataPresent

        cleanup:
        context.close()

        where:
        [document, [fetches, fetcher]] << [
            [
                '{ price(item: "tea") }',
                '{ prices(items: ["milk", "tea"]) }',
                '{ prices(items: "tea") }',
                '{ order(line: {note: "hot", item: "tea"}) }',
                '{ order(line: {more: [{item: "milk"}, {item: "tea"}]}) }',
                '{ order @offer(item: "tea") }',
                'query @offer(item: "tea") { order }',
                'query { ...Order } fragment Order on Query @offer(item: "tea") { order }',
                'query { ...Order @offer(item: "tea") } fragment Order on Query { order }',
                '{ ... on Query @offer(item: "tea") { order } }',
                'query($item: SKU @offer(item: "tea")) { price(item: $item) }',
                'query($item: SKU = "tea") { price(item: $item) }',
                'query($line: Line = {item: "tea"}) { order(line: $line) }',
                '{ ... on Query { price(item: "tea") } }',
                'query { ...Price } fragment Price on Query { price(item: "tea") }'
            ],
            [
                ['reads its arguments', { env -> env.arguments.toString() ? 10 : 0 } as DataFetcher<Integer>],
                ['has a fixed price', { env -> 10 } as DataFetcher<Integer>]
            ]
        ].combinations()
    }

    @Unroll
    void "a schema with a scalar of the application caches #document by default"() {
        given:
        ParseCounter parsed = new ParseCounter()
        GenericApplicationContext context = applicationContext([:], catalogSchema(['tea'] as Set))
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput(document).variables([item: 'tea'])

        when:
        List<ExecutionResult> results = (1..2).collect { graphQL.execute(input.build()) }

        then:
        results.every { it.errors.empty && it.dataPresent }
        parsed.count == 1

        cleanup:
        context.close()

        where:
        document << [
            '{ __typename }',
            '{ price }',
            '{ price(item: null) }',
            'query($item: SKU) { price(item: $item) }',
            'query($item: SKU!) { prices(items: [$item]) }',
            'query($item: SKU) { order(line: {item: $item, note: "hot"}) }',
            'query($item: SKU) { order @offer(item: $item) }',
            'query($item: SKU) @offer(item: $item) { order }',
            'query($item: SKU) { ...Order } fragment Order on Query @offer(item: $item) { order }',
            'query($item: SKU) { ...Order @offer(item: $item) } fragment Order on Query { order }',
            'query($item: SKU) { ... on Query @offer(item: $item) { order } }',
            '{ order(line: {note: "hot"}) @include(if: true) }',
            '{ prices(items: []) }'
        ]
    }

    void "a variable whose value a scalar no longer accepts is rejected although its document is cached"() {
        given:
        ParseCounter parsed = new ParseCounter()
        Set<String> catalog = ['tea'] as Set
        GenericApplicationContext context = applicationContext([:], catalogSchema(catalog))
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)
        ExecutionInput.Builder input = ExecutionInput.newExecutionInput('query($item: SKU) { price(item: $item) }').variables([item: 'tea'])

        when:
        ExecutionResult sold = graphQL.execute(input.build())
        catalog.remove('tea')
        ExecutionResult retired = graphQL.execute(input.build())

        then:
        sold.data == [price: 10]
        retired.errors.size() == 1
        !retired.dataPresent
        parsed.count == 1

        cleanup:
        context.close()
    }

    void "literals of a scalar of the application are cached only with explicit opt-in under #settings"() {
        given:
        ParseCounter parsed = new ParseCounter()
        GenericApplicationContext context = applicationContext(settings, catalogSchema(['tea'] as Set))
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)

        expect:
        graphQL.execute('{ price(item: "tea") }').data == [price: 10]
        graphQL.execute('{ price(item: "tea") }').data == [price: 10]
        parsed.count == parses

        cleanup:
        context.close()

        where:
        settings                                               | parses
        [:]                                                    | 2
        ['grails.gorm.graphql.documentCache.enabled': 'true']  | 1
        ['grails.gorm.graphql.documentCache.enabled': 'false'] | 2
    }

    @Unroll
    void "a literal of the fixed-format scalar the plugin registers for #type.simpleName is cached by default"() {
        given:
        ParseCounter parsed = new ParseCounter()
        Schema generator = new Schema()
        generator.dateFormats = ["yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss", 'yyyy-MM-dd', 'HH:mm:ssXXX', 'HH:mm:ss']
        generator.initialize()
        GenericApplicationContext context = applicationContext([:], echoSchema((GraphQLScalarType) generator.typeManager.getType(type)))
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)
        String document = "{ echo(value: $literal) }"

        when:
        List<ExecutionResult> results = (1..2).collect { graphQL.execute(document) }

        then:
        results.every { it.errors.empty && it.data == [echo: true] }
        parsed.count == 1

        cleanup:
        context.close()

        where:
        type               | literal
        Integer            | '1'
        Long               | '1'
        Short              | '1'
        Byte               | '1'
        Byte[]             | '[1, 2]'
        Double             | '1.5'
        Float              | '1.5'
        BigInteger         | '1'
        BigDecimal         | '1.5'
        String             | '"a"'
        Boolean            | 'true'
        Character          | '"a"'
        Character[]        | '["a", "b"]'
        UUID               | '"7b2d8c1e-52a3-4f0e-9d53-0b8f2d6f1a11"'
        URL                | '"https://grails.apache.org"'
        URI                | '"https://grails.apache.org"'
        java.sql.Time      | '"10:15:30"'
        java.sql.Date      | '"2026-01-31"'
        java.sql.Timestamp | '"2026-01-31 10:15:30"'
        Currency           | '"USD"'
        TimeZone           | '"UTC"'
        Instant            | '"2026-01-31T10:15:30Z"'
    }

    @Unroll
    void "a literal of the configurable #type.simpleName scalar is not cached by default, while variables and explicit opt-in are"() {
        given:
        List<String> formats = ["yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss", 'yyyy-MM-dd', 'HH:mm:ssXXX', 'HH:mm:ss']
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name(type.simpleName).coercing(coercing.call(formats)).build()
        GraphQLSchema schema = echoSchema(scalar)

        ParseCounter defaultLiteralParsed = new ParseCounter()
        GenericApplicationContext defaultContext = applicationContext([:], schema)
        GraphQL defaultGraphQL = counted(defaultContext.getBean('graphQL', GraphQL), defaultLiteralParsed)

        ParseCounter variableParsed = new ParseCounter()
        GraphQL variableGraphQL = counted(defaultContext.getBean('graphQL', GraphQL), variableParsed)

        ParseCounter optInParsed = new ParseCounter()
        GenericApplicationContext optInContext = applicationContext(['grails.gorm.graphql.documentCache.enabled': 'true'], schema)
        GraphQL optInGraphQL = counted(optInContext.getBean('graphQL', GraphQL), optInParsed)

        String literalDocument = "{ echo(value: \"$literal\") }"
        String variableDocument = "query(\$value: ${scalar.name}) { echo(value: \$value) }"
        ExecutionInput variableInput = ExecutionInput.newExecutionInput(variableDocument).variables([value: literal]).build()

        when:
        List<ExecutionResult> defaultLiteralResults = (1..2).collect { defaultGraphQL.execute(literalDocument) }
        List<ExecutionResult> variableResults = (1..2).collect { variableGraphQL.execute(variableInput) }
        List<ExecutionResult> optInResults = (1..2).collect { optInGraphQL.execute(literalDocument) }

        then:
        defaultLiteralResults.every { it.errors.empty && it.data == [echo: true] }
        defaultLiteralParsed.count == 2

        and:
        variableResults.every { it.errors.empty && it.data == [echo: true] }
        variableParsed.count == 1

        and:
        optInResults.every { it.errors.empty && it.data == [echo: true] }
        optInParsed.count == 1

        cleanup:
        defaultContext.close()
        optInContext.close()

        where:
        type           | literal                     | coercing
        Date           | '2026-01-31'                | { List<String> f -> new DateCoercion(f, false) }
        LocalDate      | '2026-01-31'                | { List<String> f -> new LocalDateCoercion(f) }
        LocalDateTime  | '2026-01-31T10:15:30'       | { List<String> f -> new LocalDateTimeCoercion(f) }
        LocalTime      | '10:15:30'                  | { List<String> f -> new LocalTimeCoercion(f) }
        OffsetDateTime | '2026-01-31T10:15:30+01:00' | { List<String> f -> new OffsetDateTimeCoercion(f) }
        OffsetTime     | '10:15:30+01:00'            | { List<String> f -> new OffsetTimeCoercion(f) }
        ZonedDateTime  | '2026-01-31T10:15:30+01:00' | { List<String> f -> new ZonedDateTimeCoercion(f) }
    }

    @Unroll
    void "mutating dateFormats between executions re-validates #type.simpleName literals by default"() {
        given:
        List<String> formats = new ArrayList<>([initialFormat])
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name(type.simpleName).coercing(coercing.call(formats)).build()
        // fetcher ignores arguments so only document validation coerces the literal
        GenericApplicationContext context = applicationContext([:], echoSchema(scalar, { env -> true } as DataFetcher<Boolean>))
        GraphQL graphQL = context.getBean('graphQL', GraphQL)
        String document = "{ echo(value: \"$literal\") }"

        when:
        ExecutionResult initial = graphQL.execute(document)

        then:
        initial.errors.empty
        initial.data == [echo: true]

        when: 'dateFormats is mutated to an invalid format pattern'
        formats.clear()
        formats.add('not-a-valid-pattern')
        graphQL.execute(document)

        then:
        thrown(IllegalArgumentException)

        cleanup:
        context.close()

        where:
        type           | initialFormat              | literal                     | coercing
        Date           | 'yyyy-MM-dd'               | '2026-01-31'                | { List<String> f -> new DateCoercion(f, false) }
        LocalDate      | 'yyyy-MM-dd'               | '2026-01-31'                | { List<String> f -> new LocalDateCoercion(f) }
        LocalDateTime  | "yyyy-MM-dd'T'HH:mm:ss"    | '2026-01-31T10:15:30'       | { List<String> f -> new LocalDateTimeCoercion(f) }
        LocalTime      | 'HH:mm:ss'                 | '10:15:30'                  | { List<String> f -> new LocalTimeCoercion(f) }
        OffsetDateTime | "yyyy-MM-dd'T'HH:mm:ssXXX" | '2026-01-31T10:15:30+01:00' | { List<String> f -> new OffsetDateTimeCoercion(f) }
        OffsetTime     | 'HH:mm:ssXXX'              | '10:15:30+01:00'            | { List<String> f -> new OffsetTimeCoercion(f) }
        ZonedDateTime  | "yyyy-MM-dd'T'HH:mm:ssXXX" | '2026-01-31T10:15:30+01:00' | { List<String> f -> new ZonedDateTimeCoercion(f) }
    }

    void "a literal of an ID is cached by default, and one of a scalar that extends one of the plugin is not"() {
        given:
        ParseCounter parsed = new ParseCounter()
        GenericApplicationContext context = applicationContext([:], echoSchema(scalar))
        GraphQL graphQL = counted(context.getBean('graphQL', GraphQL), parsed)

        expect:
        (1..2).every { graphQL.execute('{ echo(value: "2026-01-31T10:15:30Z") }').data == [echo: true] }
        parsed.count == parses

        cleanup:
        context.close()

        where:
        scalar                                                                                              | parses
        Scalars.GraphQLID                                                                                   | 1
        GraphQLScalarType.newScalar().name('Instant').coercing(new InstantCoercion()).build()               | 1
        GraphQLScalarType.newScalar().name('Instant').coercing(new InstantCoercion() { }).build()           | 2
    }

    /**
     * @return a schema whose fields take a scalar {@code SKU} of the application, which accepts the items in the catalog
     */
    private static GraphQLSchema catalogSchema(Set<String> catalog, DataFetcher<Integer> fetcher = { env -> 10 } as DataFetcher<Integer>) {
        GraphQLScalarType sku = GraphQLScalarType.newScalar().name('SKU').coercing(new CatalogCoercing(catalog)).build()
        GraphQLInputObjectType line = GraphQLInputObjectType.newInputObject().name('Line')
                .field(GraphQLInputObjectField.newInputObjectField().name('item').type(sku))
                .field(GraphQLInputObjectField.newInputObjectField().name('note').type(Scalars.GraphQLString))
                .field(GraphQLInputObjectField.newInputObjectField().name('more').type(GraphQLList.list(GraphQLTypeReference.typeRef('Line'))))
                .build()
        Map<String, GraphQLArgument> arguments = [
            price: GraphQLArgument.newArgument().name('item').type(sku).build(),
            prices: GraphQLArgument.newArgument().name('items').type(GraphQLList.list(GraphQLNonNull.nonNull(sku))).build(),
            order: GraphQLArgument.newArgument().name('line').type(line).build()
        ]
        GraphQLObjectType.Builder query = GraphQLObjectType.newObject().name('Query')
        GraphQLCodeRegistry.Builder registry = GraphQLCodeRegistry.newCodeRegistry()
        arguments.each { String field, GraphQLArgument argument ->
            query.field(GraphQLFieldDefinition.newFieldDefinition().name(field).type(Scalars.GraphQLInt).argument(argument))
            registry.dataFetcher(FieldCoordinates.coordinates('Query', field), fetcher)
        }
        GraphQLSchema.newSchema()
                .query(query)
                .additionalDirective(GraphQLDirective.newDirective().name('offer')
                        .validLocations(
                                Introspection.DirectiveLocation.FIELD,
                                Introspection.DirectiveLocation.QUERY,
                                Introspection.DirectiveLocation.FRAGMENT_DEFINITION,
                                Introspection.DirectiveLocation.FRAGMENT_SPREAD,
                                Introspection.DirectiveLocation.INLINE_FRAGMENT,
                                Introspection.DirectiveLocation.VARIABLE_DEFINITION)
                        .argument(GraphQLArgument.newArgument().name('item').type(sku)).build())
                .codeRegistry(registry.build())
                .build()
    }

    /**
     * @return a schema whose field {@code echo} answers whether its argument {@code value}, of the scalar, has a value
     */
    private static GraphQLSchema echoSchema(GraphQLScalarType scalar,
            DataFetcher<Boolean> fetcher = { env -> env.getArgument('value') != null } as DataFetcher<Boolean>) {
        GraphQLSchema.newSchema()
                .query(GraphQLObjectType.newObject().name('Query')
                        .field(GraphQLFieldDefinition.newFieldDefinition().name('echo').type(Scalars.GraphQLBoolean)
                                .argument(GraphQLArgument.newArgument().name('value').type(scalar))))
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry()
                        .dataFetcher(FieldCoordinates.coordinates('Query', 'echo'), fetcher).build())
                .build()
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
     * Accepts the items that are in the catalog when it is asked
     */
    private static class CatalogCoercing implements Coercing<String, String> {

        private final Set<String> catalog

        CatalogCoercing(Set<String> catalog) {
            this.catalog = catalog
        }

        @Override
        String parseValue(Object input, GraphQLContext context, Locale locale) {
            if (!catalog.contains(input)) {
                throw new CoercingParseValueException("$input is not sold")
            }
            input
        }

        @Override
        String parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
            if (!(input instanceof StringValue) || !catalog.contains(input.value)) {
                throw new CoercingParseLiteralException("$input is not sold")
            }
            input.value
        }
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
