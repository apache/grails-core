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
import graphql.execution.preparsed.PreparsedDocumentEntry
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

import spock.lang.Specification
import spock.lang.Unroll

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
    void "the errors of a document with a #type are answered again without parsing it"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        GraphQL uncached = GraphQL.newGraphQL(schema()).build()

        when:
        ExecutionResult first = graphQL.execute(query)
        ExecutionResult second = graphQL.execute(query)

        then:
        parsed.count == 1
        first.errors*.errorType == [type]
        first.toSpecification() == uncached.execute(query).toSpecification()
        second.toSpecification() == first.toSpecification()
        !second.dataPresent

        where:
        type                      | query
        ErrorType.InvalidSyntax   | '{ echo('
        ErrorType.ValidationError | '{ missing }'
    }

    void "the errors kept cannot be changed through the list they were collected in"() {
        given:
        def provider = new DefaultGraphQLPreparsedDocumentProvider()
        ExecutionInput input = ExecutionInput.newExecutionInput('{ missing }').build()
        List errors = new ArrayList(GraphQL.newGraphQL(schema()).build().execute(input).errors)

        when:
        provider.getDocumentAsync(input) { new PreparsedDocumentEntry(Document.newDocument().build(), errors) }.get()
        errors.clear()
        PreparsedDocumentEntry kept = provider.getDocumentAsync(input) { throw new AssertionError('parsed again') }.get()

        then:
        kept.hasErrors()
        kept.errors.size() == 1

        when:
        kept.errors.clear()

        then:
        thrown(UnsupportedOperationException)
    }

    void "error messages are kept for the locale they are written in"() {
        given:
        GraphQL graphQL = graphQL(new DefaultGraphQLPreparsedDocumentProvider())
        Closure<String> message = { Locale locale ->
            graphQL.execute(ExecutionInput.newExecutionInput('{ missing }').locale(locale).build()).errors[0].message
        }

        when:
        String english = message(Locale.ENGLISH)
        String german = message(Locale.GERMAN)

        then:
        english != german
        message(Locale.ENGLISH) == english
        message(Locale.GERMAN) == german
        parsed.count == 2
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
        def provider = new DefaultGraphQLPreparsedDocumentProvider()
        ExecutionInput input = ExecutionInput.newExecutionInput(echo('a')).build()
        PreparsedDocumentEntry entry = new PreparsedDocumentEntry(Document.newDocument().build())

        when:
        provider.getDocumentAsync(input) { throw new IllegalStateException('refused') }

        then:
        thrown(IllegalStateException)

        when:
        PreparsedDocumentEntry parsedNext = provider.getDocumentAsync(input) { entry }.get()

        then:
        parsedNext.is(entry)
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
        GraphQL.newGraphQL(schema()).preparsedDocumentProvider(provider).instrumentation(parsed).build()
    }

    private static String echo(String text) {
        "{ echo(text: \"${text}\") }".toString()
    }

    /**
     * @return a schema whose one field answers with its argument
     */
    private static GraphQLSchema schema() {
        DataFetcher<String> echo = { env -> env.getArgument('text') } as DataFetcher<String>
        GraphQLSchema.newSchema()
                .query(GraphQLObjectType.newObject().name('Query')
                        .field(GraphQLFieldDefinition.newFieldDefinition().name('echo').type(Scalars.GraphQLString)
                                .argument(GraphQLArgument.newArgument().name('text').type(Scalars.GraphQLString))))
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().dataFetcher(FieldCoordinates.coordinates('Query', 'echo'), echo).build())
                .build()
    }
}
