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

import java.lang.ref.WeakReference
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

import graphql.ErrorType
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.Scalars
import graphql.execution.ExecutionId
import graphql.execution.ValueUnboxer
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.introspection.GoodFaithIntrospection
import graphql.language.Document
import graphql.parser.ParserOptions
import graphql.schema.DataFetcher
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLArgument
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLObjectType
import graphql.schema.GraphQLSchema
import graphql.validation.QueryComplexityLimits
import graphql.validation.ValidationError
import graphql.validation.Validator

import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

class DefaultGraphQLPreparsedDocumentProviderSpec extends Specification {

    private final ParseCounter parsed = new ParseCounter()

    void "a document sent again is parsed once and executed each time with the variables sent with it"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        String query = 'query Echo($text: String) { echo(text: $text) }'

        when:
        List<ExecutionResult> results = ['one', 'two', 'three'].collect { String text ->
            graphQL.execute(ExecutionInput.newExecutionInput(query).variables([text: text]).build())
        }

        then:
        results*.data == [[echo: 'one'], [echo: 'two'], [echo: 'three']]
        results.every { it.errors.empty }
        parsed.count == 1
    }

    void "the operations of one document share it"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        String query = 'query A { echo(text: "a") } query B { echo(text: "b") }'

        expect:
        graphQL.execute(ExecutionInput.newExecutionInput(query).operationName('A').build()).data == [echo: 'a']
        graphQL.execute(ExecutionInput.newExecutionInput(query).operationName('B').build()).data == [echo: 'b']
        parsed.count == 1
    }

    void "documents that differ are parsed each on its own"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())

        expect:
        graphQL.execute(echo('a')).data == [echo: 'a']
        graphQL.execute(echo('b')).data == [echo: 'b']
        parsed.count == 2
    }

    @Unroll
    void "a document with a #type is parsed each time, and answered as without a cache"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        GraphQL uncached = GraphQL.newGraphQL(schema()).build()

        when:
        ExecutionResult first = graphQL.execute(query)
        ExecutionResult second = graphQL.execute(query)

        then:
        parsed.count == 2
        first.errors*.errorType == [type]
        first.toSpecification() == uncached.execute(query).toSpecification()
        second.toSpecification() == first.toSpecification()
        !second.dataPresent

        where:
        type                      | query
        ErrorType.InvalidSyntax   | '{ echo('
        ErrorType.ValidationError | '{ missing }'
    }

    @Unroll
    void "changing the errors of one execution of #query does not change those of the next"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        Map expected = GraphQL.newGraphQL(schema()).build().execute(query).toSpecification()

        when:
        ExecutionResult first = graphQL.execute(query)
        first.errors[0].locations.clear()
        if (first.errors[0] instanceof ValidationError) {
            first.errors[0].queryPath.add('other')
        }
        ExecutionResult second = graphQL.execute(query)

        then:
        first.toSpecification() != expected
        second.toSpecification() == expected

        where:
        query << ['{ echo(', '{ echo { missing } }', '{ missing }']
    }

    void "documents are kept for the locale they are executed in"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        Closure<ExecutionResult> execute = { String query, Locale locale ->
            graphQL.execute(ExecutionInput.newExecutionInput(query).locale(locale).build())
        }

        expect:
        [Locale.ENGLISH, Locale.GERMAN, Locale.ENGLISH, Locale.GERMAN].every { execute(echo('a'), it).data == [echo: 'a'] }
        parsed.count == 2
        execute('{ missing }', Locale.ENGLISH).errors[0].message != execute('{ missing }', Locale.GERMAN).errors[0].message
    }

    void "every document is parsed each time by a GraphQL that does not tell which schema it executes against"() {
        given:
        GraphQL graphQL = GraphQL.newGraphQL(schema())
                .preparsedDocumentProvider(new DefaultGraphQLPreparsedDocumentProvider()).instrumentation(parsed).build()

        when:
        List<ExecutionResult> results = (1..3).collect { graphQL.execute(echo('a')) }

        then:
        results*.data == [[echo: 'a']] * 3
        parsed.count == 3
    }

    void "a document is not kept for the other schema of a GraphQL transformed to it"() {
        given:
        GraphQL a = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        GraphQL b = a.transform { it.schema(schema('foo')) }

        expect: 'a document that is valid for one schema only is so whichever is asked first, and asked again'
        a.execute('{ echo(text: "x") }').data == [echo: 'x']
        b.execute('{ echo(text: "x") }').errors*.errorType == [ErrorType.ValidationError]
        b.execute('{ foo(text: "x") }').data == [foo: 'x']
        a.execute('{ foo(text: "x") }').errors*.errorType == [ErrorType.ValidationError]
        parsed.count == 4

        and: 'both schemas have their valid document kept'
        a.execute('{ echo(text: "x") }').data == [echo: 'x']
        b.execute('{ foo(text: "x") }').data == [foo: 'x']
        parsed.count == 4
    }

    void "a document is kept for the schema an instrumentation executes it against"() {
        given:
        GraphQLSchema other = schema('foo')
        boolean switched = false
        Instrumentation switching = new SimplePerformantInstrumentation() {
            @Override
            GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters, InstrumentationState state) {
                switched ? other : schema
            }
        }
        GraphQL graphQL = DocumentCacheInstrumentation.install(GraphQL.newGraphQL(schema())
                .preparsedDocumentProvider(new DefaultGraphQLPreparsedDocumentProvider())
                .instrumentation(new ChainedInstrumentation(parsed, switching)).build())
        Closure<ExecutionResult> execute = { boolean toOther, String query ->
            switched = toOther
            graphQL.execute(query)
        }

        expect:
        execute(false, '{ echo(text: "x") }').data == [echo: 'x']
        execute(true, '{ echo(text: "x") }').errors*.errorType == [ErrorType.ValidationError]
        execute(true, '{ foo(text: "x") }').data == [foo: 'x']
        execute(false, '{ foo(text: "x") }').errors*.errorType == [ErrorType.ValidationError]
        parsed.count == 4
        execute(false, '{ echo(text: "x") }').data == [echo: 'x']
        execute(true, '{ foo(text: "x") }').data == [foo: 'x']
        parsed.count == 4
    }

    void "an input executed again by a GraphQL that does not tell its schema is not taken for one against the first schema"() {
        given:
        def provider = new DefaultGraphQLPreparsedDocumentProvider()
        GraphQL a = graphQL(provider)
        GraphQL b = GraphQL.newGraphQL(schema('foo')).preparsedDocumentProvider(provider).build()
        ExecutionInput input = ExecutionInput.newExecutionInput(echo('x')).executionId(ExecutionId.from('same')).build()

        expect:
        a.execute(input).data == [echo: 'x']
        b.execute(input).errors*.errorType == [ErrorType.ValidationError]
    }

    void "a document is not kept for the schema another thread executes the same input against"() {
        given: 'an execution that tells its schema, foo, between when the first tells its own and when that asks for the document'
        def provider = new DefaultGraphQLPreparsedDocumentProvider()
        ExecutionInput input = ExecutionInput.newExecutionInput(echo('x')).executionId(ExecutionId.from('same')).build()
        ExecutorService executor = Executors.newSingleThreadExecutor()
        CountDownLatch told = new CountDownLatch(1)
        CountDownLatch answered = new CountDownLatch(1)
        GraphQL b = graphQL(provider).transform { it.schema(schema('foo')) }
        GraphQL waiting = onceSchemaIsTold(b) {
            told.countDown()
            assert answered.await(60, TimeUnit.SECONDS)
        }
        Future<ExecutionResult> concurrent = null
        GraphQL a = onceSchemaIsTold(graphQL(provider)) {
            concurrent = executor.submit({ waiting.execute(input) } as Callable<ExecutionResult>)
            assert told.await(60, TimeUnit.SECONDS)
        }

        when:
        ExecutionResult first = a.execute(input)
        answered.countDown()

        then: 'each is answered for its own schema'
        first.data == [echo: 'x']
        concurrent.get(60, TimeUnit.SECONDS).errors*.errorType == [ErrorType.ValidationError]

        and: 'the document the first execution parsed is not taken for one that is valid for the schema of the other'
        b.execute(echo('x')).errors*.errorType == [ErrorType.ValidationError]

        cleanup:
        answered.countDown()
        executor.shutdownNow()
    }

    void "a document executed on another thread by a GraphQL that does not tell its schema is not kept for the schema told on this one"() {
        given:
        def provider = new DefaultGraphQLPreparsedDocumentProvider()
        String query = '{ foo(text: "x") }'
        ExecutionInput input = ExecutionInput.newExecutionInput(query).executionId(ExecutionId.from('same')).build()
        ExecutorService executor = Executors.newSingleThreadExecutor()
        GraphQL untold = GraphQL.newGraphQL(schema('foo')).preparsedDocumentProvider(provider).build()
        GraphQL a = graphQL(provider)
        ExecutionResult concurrent = null
        GraphQL interrupted = onceSchemaIsTold(a) {
            concurrent = executor.submit({ untold.execute(input) } as Callable<ExecutionResult>).get(60, TimeUnit.SECONDS)
        }

        when:
        ExecutionResult first = interrupted.execute(input)

        then:
        concurrent.data == [foo: 'x']
        first.errors*.errorType == [ErrorType.ValidationError]
        a.execute(query).errors*.errorType == [ErrorType.ValidationError]

        cleanup:
        executor.shutdownNow()
    }

    void "installing the instrumentation keeps what a GraphQL is built with"() {
        given:
        ValueUnboxer unboxer = { Object value -> value } as ValueUnboxer
        GraphQL.Builder builder = GraphQL.newGraphQL(schema()).valueUnboxer(unboxer)

        when:
        GraphQL automatic = DocumentCacheInstrumentation.install(builder.build())
        GraphQL manual = DocumentCacheInstrumentation.install(builder.doNotAutomaticallyDispatchDataLoader().build())

        then:
        [automatic, manual].every { it.valueUnboxer.is(unboxer) }
        !automatic.doNotAutomaticallyDispatchDataLoader
        manual.doNotAutomaticallyDispatchDataLoader
    }

    void "the documents kept for a schema do not keep the schema"() {
        given:
        def provider = new DefaultGraphQLPreparsedDocumentProvider()

        when:
        WeakReference<GraphQLSchema> discarded = executeAgainstDiscardedSchema(provider)

        then:
        new PollingConditions(timeout: 30).eventually {
            System.gc()
            assert discarded.get() == null
        }

        and: 'the provider goes on to serve another'
        graphQL(provider).execute(echo('a')).data == [echo: 'a']
    }

    private WeakReference<GraphQLSchema> executeAgainstDiscardedSchema(DefaultGraphQLPreparsedDocumentProvider provider) {
        GraphQLSchema schema = schema()
        assert DocumentCacheInstrumentation.install(GraphQL.newGraphQL(schema).preparsedDocumentProvider(provider).build())
                .execute(echo('a')).data == [echo: 'a']
        new WeakReference<>(schema)
    }

    @Unroll
    void "a document kept is held to the #rule of the JVM once they change, and answered again once they are restored"() {
        given:
        JvmRules rules = new JvmRules()
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        GraphQL uncached = GraphQL.newGraphQL(schema()).build()
        Closure<Boolean> answersAsUncached = { graphQL.execute(query).toSpecification() == uncached.execute(query).toSpecification() }

        when:
        lenient.call()
        Map underLenient = graphQL.execute(query).toSpecification()

        then:
        answersAsUncached()

        when:
        strict.call()
        Map underStrict = graphQL.execute(query).toSpecification()

        then:
        underStrict != underLenient
        underStrict.errors
        answersAsUncached()

        when:
        lenient.call()

        then:
        answersAsUncached()

        cleanup:
        rules.restore()

        where:
        rule                        | query                                                                      | lenient                                        | strict
        'parser options'            | '{ a: echo(text: "a") b: echo(text: "b") }'                                | { }                                            | { ParserOptions.setDefaultOperationParserOptions(ParserOptions.newParserOptions().maxTokens(2).build()) }
        'complexity limits'         | '{ a: echo(text: "a") b: echo(text: "b") }'                                | { }                                            | { QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.newLimits().maxFieldsCount(1).build()) }
        'number of errors'          | '{ a b c d }'                                                              | { Validator.setMaxValidationErrors(100) }      | { Validator.setMaxValidationErrors(1) }
        'good faith introspection'  | '{ a: __schema { types { name } } b: __schema { types { name } } }'        | { GoodFaithIntrospection.enabledJvmWide(false) } | { GoodFaithIntrospection.enabledJvmWide(true) }
    }

    void "a document is not kept for the rules it was first asked under when they change while it is parsed"() {
        given:
        JvmRules rules = new JvmRules()
        QueryComplexityLimits strict = QueryComplexityLimits.newLimits().maxFieldsCount(1).build()
        Instrumentation relaxing = new SimplePerformantInstrumentation() {
            @Override
            InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters, InstrumentationState state) {
                QueryComplexityLimits.setDefaultLimits(rules.complexityLimits)
                super.beginParse(parameters, state)
            }
        }
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        GraphQL relaxed = graphQL.transform { it.instrumentation(new ChainedInstrumentation(relaxing, graphQL.instrumentation)) }
        String query = '{ a: echo(text: "a") b: echo(text: "b") }'

        when:
        QueryComplexityLimits.setDefaultLimits(strict)
        ExecutionResult parsedRelaxed = relaxed.execute(query)

        then:
        parsedRelaxed.data == [a: 'a', b: 'b']

        when:
        QueryComplexityLimits.setDefaultLimits(strict)
        ExecutionResult parsedStrict = graphQL.execute(query)

        then:
        !parsedStrict.errors.empty

        cleanup:
        rules.restore()
    }

    void "the least recently used document makes room for a new one"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider(2))

        when: 'the second document is the least recently used when the third comes'
        ['a', 'b', 'a', 'c'].each { graphQL.execute(echo(it)) }

        then:
        parsed.count == 3

        when:
        ['a', 'c'].each { graphQL.execute(echo(it)) }

        then:
        parsed.count == 3

        when:
        ExecutionResult evicted = graphQL.execute(echo('b'))

        then:
        evicted.data == [echo: 'b']
        parsed.count == 4
    }

    void "long documents make room for each other before the number of documents is reached"() {
        given: 'room for eight documents of an average length, and documents of over a third of it'
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider(8))
        Closure<String> longEcho = { String text -> echo(text) + ' ' * 12000 }

        when:
        ['a', 'b', 'a', 'b'].each { graphQL.execute(longEcho(it)) }

        then: 'two are kept'
        parsed.count == 2

        when:
        ['c', 'b', 'c', 'a'].each { graphQL.execute(longEcho(it)) }

        then: 'the third took the place of the first'
        parsed.count == 4
    }

    void "a document longer than all the room there is does not push out the others"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider(1))
        String tooLong = echo('long') + ' ' * 5000

        when:
        [echo('a'), tooLong, tooLong, echo('a')].each { graphQL.execute(it) }

        then:
        parsed.count == 3
    }

    @Unroll
    void "every document is parsed each time with a maximum of #maxSize"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider(maxSize))

        when:
        List<ExecutionResult> results = (1..3).collect { graphQL.execute(echo('a')) }

        then:
        results*.data == [[echo: 'a']] * 3
        parsed.count == 3

        where:
        maxSize << [0, -1]
    }

    @Unroll
    void "an execution with #rule of its own is held to them, and leaves nothing to the others"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        String query = '{ a: echo(text: "a") b: echo(text: "b") }'
        ExecutionInput strict = ExecutionInput.newExecutionInput(query).graphQLContext([(key): value]).build()

        expect:
        !graphQL.execute(strict).errors.empty
        graphQL.execute(query).data == [a: 'a', b: 'b']
        !graphQL.execute(strict).errors.empty
        graphQL.execute(query).data == [a: 'a', b: 'b']
        parsed.count == 3

        where:
        rule             | key                       | value
        'parser options' | ParserOptions             | ParserOptions.newParserOptions().maxTokens(2).build()
        'limits'         | QueryComplexityLimits.KEY | QueryComplexityLimits.newLimits().maxFieldsCount(1).build()
    }

    void "nothing is kept of a document whose parsing fails with an exception"() {
        given:
        boolean refuse = true
        Instrumentation refusing = new SimplePerformantInstrumentation() {
            @Override
            InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters, InstrumentationState state) {
                if (refuse) {
                    throw new IllegalStateException('refused')
                }
                super.beginParse(parameters, state)
            }
        }
        GraphQL cached = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        GraphQL graphQL = cached.transform { it.instrumentation(new ChainedInstrumentation(refusing, cached.instrumentation)) }

        when:
        graphQL.execute(echo('a'))

        then:
        thrown(IllegalStateException)

        when:
        refuse = false

        then:
        graphQL.execute(echo('a')).data == [echo: 'a']
        graphQL.execute(echo('a')).data == [echo: 'a']
        parsed.count == 1
    }

    void "concurrent executions each get the answer to their own document"() {
        given: 'more documents than are kept'
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider(4))
        int threads = 8
        ExecutorService executor = Executors.newFixedThreadPool(threads)
        CountDownLatch start = new CountDownLatch(1)

        when:
        List<Future<Boolean>> answers = (0..<threads).collect { int thread ->
            executor.submit({
                start.await()
                (0..<500).every { int i ->
                    String text = "t${(i + thread) % 10}"
                    graphQL.execute(echo(text)).data == [echo: text]
                }
            } as Callable<Boolean>)
        }
        start.countDown()

        then:
        answers.every { it.get(60, TimeUnit.SECONDS) }

        when: 'one document is executed again on its own'
        graphQL.execute(echo('last'))
        int before = parsed.count
        graphQL.execute(echo('last'))

        then:
        parsed.count == before

        cleanup:
        executor.shutdownNow()
    }

    private GraphQL graphQL(DefaultGraphQLPreparsedDocumentProvider provider) {
        DocumentCacheInstrumentation.install(
                GraphQL.newGraphQL(schema()).preparsedDocumentProvider(provider).instrumentation(parsed).build())
    }

    /**
     * @return the GraphQL with an action run in each execution after its schema is told, and before its document is asked for
     */
    private static GraphQL onceSchemaIsTold(GraphQL graphQL, Closure<?> action) {
        Instrumentation acting = new SimplePerformantInstrumentation() {
            @Override
            GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters, InstrumentationState state) {
                action.call()
                schema
            }
        }
        graphQL.transform { it.instrumentation(new ChainedInstrumentation(graphQL.instrumentation, acting)) }
    }

    private static String echo(String text) {
        "{ echo(text: \"${text}\") }".toString()
    }

    /**
     * @return a schema whose one field answers with its argument
     */
    private static GraphQLSchema schema(String field = 'echo') {
        DataFetcher<String> echo = { env -> env.getArgument('text') } as DataFetcher<String>
        GraphQLSchema.newSchema()
                .query(GraphQLObjectType.newObject().name('Query')
                        .field(GraphQLFieldDefinition.newFieldDefinition().name(field).type(Scalars.GraphQLString)
                                .argument(GraphQLArgument.newArgument().name('text').type(Scalars.GraphQLString))))
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().dataFetcher(FieldCoordinates.coordinates('Query', field), echo).build())
                .build()
    }

    /**
     * The rules of the JVM as a test finds them, for it to leave them so
     */
    private static class JvmRules {

        final ParserOptions parserOptions = ParserOptions.getDefaultOperationParserOptions()
        final QueryComplexityLimits complexityLimits = QueryComplexityLimits.getDefaultLimits()
        final int maxValidationErrors = Validator.getMaxValidationErrors()
        final boolean goodFaithIntrospection = GoodFaithIntrospection.isEnabledJvmWide()

        void restore() {
            ParserOptions.setDefaultOperationParserOptions(parserOptions)
            QueryComplexityLimits.setDefaultLimits(complexityLimits)
            Validator.setMaxValidationErrors(maxValidationErrors)
            GoodFaithIntrospection.enabledJvmWide(goodFaithIntrospection)
        }
    }
}
