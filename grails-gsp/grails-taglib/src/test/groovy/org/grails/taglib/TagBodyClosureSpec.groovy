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
package org.grails.taglib

import spock.lang.Specification

import org.grails.buffer.StreamCharBuffer
import org.grails.encoder.CodecIdentifier
import org.grails.encoder.DefaultCodecIdentifier
import org.grails.encoder.Encoder
import org.grails.encoder.impl.HTMLEncoder
import org.grails.encoder.impl.NoneEncoder
import org.grails.encoder.impl.RawCodec
import org.grails.taglib.encoder.DefaultOutputContextLookup
import org.grails.taglib.encoder.OutputContext
import org.grails.taglib.encoder.OutputEncodingStack
import org.grails.taglib.encoder.OutputEncodingStackAttributes

/**
 * Writing a tag body with {@link TagOutput#writeBody} against writing what calling the body returns.
 */
class TagBodyClosureSpec extends Specification {

    void 'a body that #description is written as "out << body()" writes it, isolated from the outer buffer'() {
        when:
        def appended = render(body) { Writer out, Closure tagBody -> out << tagBody() }
        def written = render(body) { Writer out, Closure tagBody -> TagOutput.writeBody(out, tagBody) }

        then:
        appended.output == "<a>${expected}</a>"
        written.output == appended.output

        and: 'the body is isolated in its own capture buffer until it succeeds'
        appended.captured
        written.captured

        where:
        description                                  | expected              | body
        'does nothing'                               | ''                    | { stack -> null }
        'writes markup'                              | '<b>x</b>'            | { stack -> stack.staticWriter.write('<b>x</b>') }
        'writes an expression'                       | '&lt;x&gt;'           | { stack -> stack.expressionWriter.print('<x>'); null }
        'writes to the output of tags'               | '<x>'                 | { stack -> stack.taglibWriter << '<x>' }
        'writes through several writers in turn'     | '<b>&lt;1&gt;2</b>3'  | { stack ->
            stack.staticWriter.write('<b>')
            stack.expressionWriter.print('<1>')
            stack.taglibWriter << '2'
            stack.staticWriter.write('</b>')
            stack.taglibWriter << 3
        }
        'writes more than a chunk of the buffer'     | 'x' * 5000            | { stack -> 5000.times { stack.staticWriter.write('x') } }
        'returns a string'                           | 'returned'            | { stack -> 'returned' }
        'returns a GString'                          | 'returned 1'          | { stack -> "returned ${1}" }
        'returns a number'                           | '42'                  | { stack -> 42 }
        'returns a buffer'                           | 'buffer'              | { stack -> buffer('buffer') }
        'returns an empty string'                    | ''                    | { stack -> '' }
        'returns a writer'                           | ''                    | { stack -> new StringWriter() }
        'writes a string and returns another'        | 'written'             | { stack -> stack.taglibWriter << 'written'; 'returned' }
        'writes a buffer and returns a string'       | 'written'             | { stack -> stack.taglibWriter << buffer('written'); 'returned' }
        'writes an empty string and returns another' | 'returned'            | { stack -> stack.taglibWriter << ''; 'returned' }
        'writes an empty buffer and returns a string' | 'returned'           | { stack -> stack.taglibWriter << buffer(''); 'returned' }
        'writes null and returns a string'           | 'returned'            | { stack -> stack.taglibWriter << null; 'returned' }
        'returns output captured inside it'          | 'inner'               | { stack ->
            def capture = new GroovyPageTagWriter()
            stack.push(capture)
            stack.taglibWriter << 'inner'
            stack.pop()
            capture.buffer
        }
    }

    void 'a body is captured when the output of the tag is #description'() {
        given:
        def body = { stack ->
            stack.staticWriter.write('<b>')
            stack.expressionWriter.print('<x>')
            stack.staticWriter.write('</b>')
        }

        when:
        def appended = render(body, settings) { Writer out, Closure tagBody -> out << tagBody() }
        def written = render(body, settings) { Writer out, Closure tagBody -> TagOutput.writeBody(out, tagBody) }

        then:
        written.output == expected
        appended.output == expected
        written.captured

        where:
        description                       | settings                             || expected
        'encoded'                         | [taglibEncoder: new HTMLEncoder()]   || '&lt;a&gt;&lt;b&gt;&lt;x&gt;&lt;/b&gt;&lt;/a&gt;'
        'marked as raw'                   | [taglibEncoder: new RawCodec()]    || '<a><b>&lt;x&gt;</b></a>'
        'not a buffer'                    | [target: new StringWriter()]         || '<a><b>&lt;x&gt;</b></a>'
        'a buffer passing its content on' | [target: connectedWriter()]          || '<a><b>&lt;x&gt;</b></a>'
        'the current writer of a request' | [autoSync: true]                     || '<a><b>&lt;x&gt;</b></a>'
    }

    void 'a previously read buffer receives the body only after it succeeds'() {
        when:
        def written = render({ stack -> stack.taglibWriter << 'body' }) { Writer out, Closure tagBody ->
            def target = out.outputStack.currentOriginalWriter
            target.buffer.reader.withCloseable { assert it.read() == (int) '<' }
            TagOutput.writeBody(out, tagBody)
        }

        then:
        written.captured
        written.output == '<a>body</a>'
    }

    void 'a body keeps the encoding state of its output, for an encoder that is applied to it later'() {
        given:
        def body = { stack ->
            stack.staticWriter.write('<b>')
            stack.expressionWriter.print('<x>')
        }

        when:
        def written = render(body) { Writer out, Closure tagBody -> TagOutput.writeBody(out, tagBody) }

        then: 'what the body encoded is not encoded again'
        written.buffer.encodeToBuffer(new HTMLEncoder()).toString() == '&lt;a&gt;&lt;b&gt;&lt;x&gt;&lt;/a&gt;'
    }

    void 'a body inside a body is isolated from the outer tag and produces the expected output'() {
        given:
        List<Writer> seenWriters = []

        when:
        def written = render({ stack ->
            seenWriters << stack.currentOriginalWriter
            def inner = new TagBodyClosure(this, stack.outputContext, { ->
                seenWriters << stack.currentOriginalWriter
                stack.taglibWriter << 'inner'
            })
            stack.taglibWriter << '<i>'
            TagOutput.writeBody(stack.taglibWriter, inner)
            stack.taglibWriter << '</i>'
        }) { Writer out, Closure tagBody -> TagOutput.writeBody(out, tagBody) }

        then:
        written.output == '<a><i>inner</i></a>'
        written.captured
        seenWriters.size() == 2
        !seenWriters[0].is(seenWriters[1])
    }

    void 'sequential writeBody calls isolate capture writers, pool small backing arrays, and preserve sub-buffered large bodies'() {
        given:
        OutputContext context = new DefaultOutputContextLookup.DefaultOutputContext()
        context.createAndRegisterRootBinding()
        def target = new GroovyPageTagWriter()
        def stack = OutputEncodingStack.currentStack(new OutputEncodingStackAttributes.Builder()
                .outputContext(context)
                .allowCreate(true)
                .autoSync(false)
                .topWriter(target)
                .staticEncoder(new NoneEncoder())
                .expressionEncoder(new HTMLEncoder())
                .defaultTaglibEncoder(new NoneEncoder())
                .build())
        List<Writer> seen = []
        def firstSmall = new TagBodyClosure(this, context, { ->
            seen << stack.currentOriginalWriter
            stack.taglibWriter << 'one'
        })
        def secondSmall = new TagBodyClosure(this, context, { ->
            seen << stack.currentOriginalWriter
            stack.taglibWriter << 'two'
        })
        String largeText = 'L' * 2000
        def largeBody = new TagBodyClosure(this, context, { ->
            seen << stack.currentOriginalWriter
            stack.taglibWriter << largeText
        })
        def afterLarge = new TagBodyClosure(this, context, { ->
            seen << stack.currentOriginalWriter
            stack.taglibWriter << 'three'
        })

        when:
        TagOutput.writeBody(stack.taglibWriter, firstSmall)
        char[] pooledAfterFirst = stack.pollCaptureCharArray()
        stack.recycleCaptureCharArray(pooledAfterFirst)
        TagOutput.writeBody(stack.taglibWriter, secondSmall)
        TagOutput.writeBody(stack.taglibWriter, largeBody)
        char[] pooledAfterLarge = stack.pollCaptureCharArray()
        TagOutput.writeBody(stack.taglibWriter, afterLarge)
        stack.pop()

        then:
        target.toString() == "onetwo${largeText}three"
        pooledAfterFirst != null
        pooledAfterLarge == null
        !seen[0].is(target)
        !seen[1].is(seen[0])
        !seen[2].is(seen[1])
        !seen[3].is(seen[2])
    }

    void 'a Writable retaining its destination Writer cannot corrupt subsequent bodies'() {
        given:
        OutputContext context = new DefaultOutputContextLookup.DefaultOutputContext()
        context.createAndRegisterRootBinding()
        def target = new GroovyPageTagWriter()
        def stack = OutputEncodingStack.currentStack(new OutputEncodingStackAttributes.Builder()
                .outputContext(context)
                .allowCreate(true)
                .autoSync(false)
                .topWriter(target)
                .staticEncoder(new NoneEncoder())
                .expressionEncoder(new HTMLEncoder())
                .defaultTaglibEncoder(new NoneEncoder())
                .build())
        Writer retainedWriter = null
        Writable retainingWritable = { Writer w ->
            retainedWriter = w
            w.write('one')
            w
        } as Writable
        def firstBody = new TagBodyClosure(this, context, { ->
            stack.taglibWriter << retainingWritable
        })
        def secondBody = new TagBodyClosure(this, context, { ->
            stack.taglibWriter << 'two'
        })
        def thirdBody = new TagBodyClosure(this, context, { ->
            retainedWriter.write('during')
            stack.taglibWriter << 'three'
        })

        when:
        TagOutput.writeBody(stack.taglibWriter, firstBody)
        retainedWriter.write('stale')
        TagOutput.writeBody(stack.taglibWriter, secondBody)
        TagOutput.writeBody(stack.taglibWriter, thirdBody)
        stack.pop()

        then:
        retainedWriter != null
        target.toString() == 'onetwothree'
    }

    void 'an empty child StreamCharBuffer with preferSubChunkWhenWritingToOtherBuffer is linked and receives deferred output'() {
        given:
        def runWith = { Closure writeBody ->
            OutputContext context = new DefaultOutputContextLookup.DefaultOutputContext()
            context.createAndRegisterRootBinding()
            def target = new GroovyPageTagWriter()
            def stack = OutputEncodingStack.currentStack(new OutputEncodingStackAttributes.Builder()
                    .outputContext(context)
                    .allowCreate(true)
                    .autoSync(false)
                    .topWriter(target)
                    .staticEncoder(new NoneEncoder())
                    .expressionEncoder(new HTMLEncoder())
                    .defaultTaglibEncoder(new NoneEncoder())
                    .build())
            def deferred = new StreamCharBuffer()
            deferred.preferSubChunkWhenWritingToOtherBuffer = true
            def body = new TagBodyClosure(this, context, { ->
                stack.taglibWriter << deferred
            })
            stack.taglibWriter << '<a>'
            writeBody.call(stack.taglibWriter, body)
            stack.taglibWriter << '</a>'
            deferred.writer.write('later')
            deferred.writer.flush()
            stack.pop()
            target.toString()
        }

        expect:
        runWith { Writer out, Closure tagBody -> out << tagBody() } == '<a>later</a>'
        runWith { Writer out, Closure tagBody -> TagOutput.writeBody(out, tagBody) } == '<a>later</a>'
    }

    void 'mutating capture buffer configuration or calling setOut does not leak into the next body'() {
        given:
        OutputContext context = new DefaultOutputContextLookup.DefaultOutputContext()
        context.createAndRegisterRootBinding()
        def target = new GroovyPageTagWriter()
        def stack = OutputEncodingStack.currentStack(new OutputEncodingStackAttributes.Builder()
                .outputContext(context)
                .allowCreate(true)
                .autoSync(false)
                .topWriter(target)
                .staticEncoder(new NoneEncoder())
                .expressionEncoder(new HTMLEncoder())
                .defaultTaglibEncoder(new NoneEncoder())
                .build())
        int defaultMinSize = new StreamCharBuffer().writeDirectlyToConnectedMinSize
        int observedSecondMinSize = -1
        def sideWriter = new StringWriter()
        def mutatingBody = new TagBodyClosure(this, context, { ->
            GroovyPageTagWriter current = (GroovyPageTagWriter) stack.currentOriginalWriter
            current.buffer.writeDirectlyToConnectedMinSize = 7
            current.setOut(sideWriter)
            stack.taglibWriter << 'first'
        })
        def nextBody = new TagBodyClosure(this, context, { ->
            GroovyPageTagWriter current = (GroovyPageTagWriter) stack.currentOriginalWriter
            observedSecondMinSize = current.buffer.writeDirectlyToConnectedMinSize
            current.write('two')
        })

        when:
        TagOutput.writeBody(stack.taglibWriter, mutatingBody)
        TagOutput.writeBody(stack.taglibWriter, nextBody)
        stack.pop()

        then:
        observedSecondMinSize == defaultMinSize
        target.toString() == 'firsttwo'
        sideWriter.toString() == ''
    }

    void 'cached encoding writers recover after a transient destination IOException across push and pop for #writerKind'() {
        given:
        OutputContext context = new DefaultOutputContextLookup.DefaultOutputContext()
        context.createAndRegisterRootBinding()
        def flakyTarget = new FailOnceWriter()
        def nonStreamingEncoder = new NonStreamingIdentityEncoder()
        def stack = OutputEncodingStack.currentStack(new OutputEncodingStackAttributes.Builder()
                .outputContext(context)
                .allowCreate(true)
                .autoSync(false)
                .topWriter(flakyTarget)
                .outEncoder(nonStreamingEncoder)
                .staticEncoder(nonStreamingEncoder)
                .expressionEncoder(nonStreamingEncoder)
                .defaultTaglibEncoder(nonStreamingEncoder)
                .build())
        Writer activeProxy = selectWriter.call(stack)
        def innerBody = new TagBodyClosure(this, context, { ->
            stack.taglibWriter << 'inner'
        })

        when: 'first write triggers a transient IOException when the stack flushes on push'
        activeProxy.write('first')
        TagOutput.writeBody(activeProxy, innerBody)
        activeProxy.write('after')
        stack.flushActiveWriter()
        stack.pop()

        then: 'subsequent writes after pop are not swallowed by a troubled cached writer'
        flakyTarget.toString() == 'innerafter'

        where:
        writerKind         | selectWriter
        'outWriter'        | { OutputEncodingStack s -> s.outWriter }
        'staticWriter'     | { OutputEncodingStack s -> s.staticWriter }
        'expressionWriter' | { OutputEncodingStack s -> s.expressionWriter }
        'taglibWriter'     | { OutputEncodingStack s -> s.taglibWriter }
    }

    void 'the output of the tag stays usable after a body that throws'() {
        given:
        def output = null

        when:
        output = render({ stack -> stack.taglibWriter << 'partial'; throw new IllegalStateException('failed') }) { Writer out, Closure tagBody ->
            try {
                TagOutput.writeBody(out, tagBody)
            } catch (IllegalStateException e) {
                out << e.message
            }
        }.output

        then:
        output == '<a>failed</a>'
    }

    void 'a body that is not a TagBodyClosure is written as "out << body()" writes it'() {
        given:
        def out = writer

        when:
        TagOutput.writeBody(out, body)

        then:
        out.toString() == expected

        where:
        writer                    | body                                       || expected
        new GroovyPageTagWriter() | TagOutput.EMPTY_BODY_CLOSURE               || ''
        new GroovyPageTagWriter() | new TagOutput.ConstantClosure('constant')  || 'constant'
        new GroovyPageTagWriter() | { -> 'returned' }                          || 'returned'
        new GroovyPageTagWriter() | { -> null }                                || ''
        new StringWriter()        | new TagOutput.ConstantClosure('constant')  || 'constant'
        new StringWriter()        | { -> "returned ${1}" }                     || 'returned 1'
    }

    void 'a TagBodyClosure subclass that overrides call() is invoked through call() for #description'() {
        given:
        OutputContext context = new DefaultOutputContextLookup.DefaultOutputContext()
        context.createAndRegisterRootBinding()
        def stack = OutputEncodingStack.currentStack(new OutputEncodingStackAttributes.Builder()
                .outputContext(context)
                .allowCreate(true)
                .autoSync(false)
                .topWriter(target)
                .staticEncoder(new NoneEncoder())
                .expressionEncoder(new HTMLEncoder())
                .defaultTaglibEncoder(new NoneEncoder())
                .build())
        def out = useStackWriter ? stack.taglibWriter : target
        def body = new OverridingTagBodyClosure(this, context, { ->
            stack.taglibWriter << 'IGNORED'
        })

        when:
        TagOutput.writeBody(out, body)
        stack.pop()

        then:
        target.toString() == 'OVERRIDDEN'

        where:
        description                     | target                    | useStackWriter
        'a StringWriter'                | new StringWriter()        | false
        'a GroovyPageTagWriter directly'| new GroovyPageTagWriter() | false
        'a tag writer on the stack'     | new GroovyPageTagWriter() | true
    }

    /**
     * Renders a tag that writes its body between two parts of its own.
     */
    private Map render(Closure body, Map settings = [:], Closure writeBody) {
        OutputContext context = new DefaultOutputContextLookup.DefaultOutputContext()
        context.createAndRegisterRootBinding()
        Writer target = settings.target != null ? settings.target : new GroovyPageTagWriter()
        def stack = OutputEncodingStack.currentStack(new OutputEncodingStackAttributes.Builder()
                .outputContext(context)
                .allowCreate(true)
                .autoSync(settings.autoSync ?: false)
                .topWriter(target)
                .staticEncoder(new NoneEncoder())
                .expressionEncoder(new HTMLEncoder())
                .taglibEncoder((Encoder) settings.taglibEncoder)
                .defaultTaglibEncoder(new NoneEncoder())
                .build())
        Writer level = stack.currentOriginalWriter
        boolean captured = false
        def tagBody = new TagBodyClosure(this, context, { ->
            captured = !stack.currentOriginalWriter.is(level)
            body.call(stack)
        })

        def out = stack.taglibWriter
        out << '<a>'
        writeBody.call(out, tagBody)
        out << '</a>'
        stack.pop()

        def buffer = target instanceof GroovyPageTagWriter ? target.buffer : null
        def output = target.toString()
        if (settings.target instanceof StringWriter) {
            // Shared between the renderings of one iteration
            settings.target.buffer.setLength(0)
        } else if (settings.target != null) {
            target.flush()
            output = settings.target.destination.toString()
            settings.target.destination.buffer.setLength(0)
        }
        [output: output, buffer: buffer, captured: captured]
    }

    private static StreamCharBuffer buffer(String content) {
        def buffer = new StreamCharBuffer()
        buffer.writer.write(content)
        buffer
    }

    private static Writer connectedWriter() {
        new ConnectedWriter()
    }

    static class ConnectedWriter extends GroovyPageTagWriter {

        final StringWriter destination = new StringWriter()

        ConnectedWriter() {
            buffer.connectTo(destination)
        }
    }

    static class OverridingTagBodyClosure extends TagBodyClosure {

        OverridingTagBodyClosure(Object owner, OutputContext outputContext, Closure<?> bodyClosure) {
            super(owner, outputContext, bodyClosure)
        }

        @Override
        Object call() {
            'OVERRIDDEN'
        }
    }

    static class FailOnceWriter extends Writer {

        private final StringWriter delegate = new StringWriter()
        private boolean failedOnce = false

        @Override
        void write(char[] cbuf, int off, int len) throws IOException {
            if (!failedOnce) {
                failedOnce = true
                throw new IOException('transient write failure')
            }
            delegate.write(cbuf, off, len)
        }

        @Override
        void flush() throws IOException {
            delegate.flush()
        }

        @Override
        void close() throws IOException {
            delegate.close()
        }

        @Override
        String toString() {
            delegate.toString()
        }
    }

    static class NonStreamingIdentityEncoder implements Encoder {

        private final CodecIdentifier codecIdentifier = new DefaultCodecIdentifier('TestNonStreaming')

        @Override
        CodecIdentifier getCodecIdentifier() {
            codecIdentifier
        }

        @Override
        Object encode(Object o) {
            o
        }

        @Override
        boolean isSafe() {
            false
        }

        @Override
        boolean isApplyToSafelyEncoded() {
            true
        }

        @Override
        void markEncoded(CharSequence string) {
        }
    }
}
