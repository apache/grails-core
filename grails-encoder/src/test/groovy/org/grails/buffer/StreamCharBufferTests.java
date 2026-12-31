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
package org.grails.buffer;

import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.CharArrayWriter;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.io.Writer;
import java.util.Arrays;
import java.util.List;

import grails.io.IOUtils;
import org.grails.encoder.ChainedEncoders;
import org.grails.encoder.DefaultEncodingStateRegistry;
import org.grails.encoder.EncodedAppender;
import org.grails.encoder.EncodedAppenderFactory;
import org.grails.encoder.EncodedAppenderWriter;
import org.grails.encoder.Encoder;
import org.grails.encoder.EncodesToWriterAdapter;
import org.grails.encoder.EncodingStateRegistry;
import org.grails.encoder.StreamingEncoder;
import org.grails.encoder.WriterEncodedAppender;
import org.grails.encoder.impl.HTMLEncoder;
import org.grails.encoder.impl.RawCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;


/**
 * Unit tests for StreamCharBuffer.
 *
 * @author Lari Hotari, Sagire Software Oy
 */
public class StreamCharBufferTests {
    private static final int TESTROUNDS = 1;
    static char[] testbuffer = new char[Short.MAX_VALUE];

    @BeforeEach
    protected void setUp() throws Exception {
        if (testbuffer == null) {
            for (int i = 0; i < TESTROUNDS; i++) {
                for (int j = 0; j < Short.MAX_VALUE; j++) {
                    testbuffer[i * Short.MAX_VALUE + j] = (char) j;
                }
            }
        }
    }

    @Test
    public void testEquals() throws Exception {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.flush();

        assertEquals(charBuffer,"ABCDE");
        assertEquals(charBuffer.hashCode(), "ABCDE".hashCode());
        assertFalse(charBuffer.equals("odifjdsof"));
        StreamCharBuffer charBuffer2 = new StreamCharBuffer();
        Writer writer2=charBuffer2.getWriter();
        writer2.write("ABCDE");
        writer2.flush();

        assertEquals(charBuffer,charBuffer2);
        assertEquals(charBuffer.hashCode(),charBuffer2.hashCode());
    }

    @Test
    public void testSerialization() throws Exception {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.flush();

        // Serialize to a byte array
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ObjectOutputStream out = new ObjectOutputStream(bos);
        out.writeObject(charBuffer);
        out.close();

        byte[] bytes = bos.toByteArray();
        ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes));

        charBuffer = (StreamCharBuffer) in.readObject();

        assertEquals("ABCDE", charBuffer.toString());
        assertEquals(5, charBuffer.size());

        charBuffer.getWriter().write("12345");
        assertEquals("ABCDE12345", charBuffer.toString());
        assertEquals(10, charBuffer.size());
    }

    @Test
    public void testBufferedConnectedStringWriting() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer(10,0,10);
        charBuffer.setSubStringChunkMinSize(6);
        charBuffer.setWriteDirectlyToConnectedMinSize(6);
        doBufferedTesting(charBuffer);
    }

    @Test
    public void testBufferedConnectedStringWritingResizeableChunkSize() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer(10);
        charBuffer.setSubStringChunkMinSize(6);
        charBuffer.setWriteDirectlyToConnectedMinSize(6);
        doBufferedTesting(charBuffer);
    }

    private void doBufferedTesting(StreamCharBuffer charBuffer) throws IOException {
        StringWriter sw=new StringWriter();
        charBuffer.connectTo(sw);
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.write("12345".toCharArray());
        writer.write("A");
        assertEquals("ABCDE12345", sw.toString());
        writer.write("1234567");
        writer.flush();
        if (StringCharArrayAccessor.isEnabled()) {
            assertEquals("ABCDE12345A1234567", sw.toString());
        }
        writer.write("ABCDE");
        writer.write("67890".toCharArray());
        writer.close();
        assertEquals("ABCDE12345A1234567ABCDE67890", sw.toString());
        assertEquals(0, charBuffer.size());
    }

    @Test
    public void appendablePreservesOptedInSubBuffersAndSnapshotsOrdinaryBuffers() throws IOException {
        StreamCharBuffer page = new StreamCharBuffer();
        StreamCharBuffer body = new StreamCharBuffer(8);
        body.getWriter().write("before");
        Appendable layout = new GrailsPrintWriter(page.getWriter());
        layout.append(body).append('|');
        body.setPreferSubChunkWhenWritingToOtherBuffer(true);
        layout.append(body).append('|').append(body, 0, 3);
        body.getWriter().write(" after");
        body.getWriter().flush();
        assertEquals("before|before after|bef", page.toString());
    }

    @Test
    public void appendableRetainsEncodingAcrossNestedBuffers() throws IOException {
        HTMLEncoder html = new HTMLEncoder();
        StreamCharBuffer body = new StreamCharBuffer();
        body.setPreferSubChunkWhenWritingToOtherBuffer(true);
        body.getWriterForEncoder(html, null).write("<a>");
        body.getWriter().write("&");
        StreamCharBuffer layout = new StreamCharBuffer();
        Appendable out = new GrailsPrintWriter(layout.getWriterForEncoder(html, null));
        out.append(body);
        assertEquals("&lt;a&gt;&amp;", layout.toString());
    }

    @Test
    public void appendableSnapshotsSelfAppendThroughDirectWriter() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        appendTo(x).append(x);
        assertEquals("XX", x.toString());
    }

    @Test
    public void appendableSnapshotsSelfAppendThroughEncodedAppenderWriter() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        encodedAppendTo(x).append(x);
        assertEquals("XX", x.toString());
    }

    @Test
    public void appendableRetainsEncodingInSelfAppendSnapshot() throws IOException {
        StreamCharBuffer buffer = subChunkBuffer("");
        Writer encodingWriter = buffer.getWriterForEncoder(new HTMLEncoder(), null);
        encodingWriter.write("<a>");
        new GrailsPrintWriter(encodingWriter).append((CharSequence) buffer);
        assertEquals("&lt;a&gt;&lt;a&gt;", buffer.toString());
    }

    @Test
    public void appendableSnapshotsLargeSelfAppend() throws IOException {
        String text = "0123456789".repeat(200);
        StreamCharBuffer direct = subChunkBuffer(text);
        appendTo(direct).append(direct);
        assertEquals(text + text, direct.toString());

        StreamCharBuffer encoded = subChunkBuffer(text);
        encodedAppendTo(encoded).append(encoded);
        assertEquals(text + text, encoded.toString());
    }

    @Test
    public void appendableSnapshotsBufferContainingTheDestination() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        StreamCharBuffer y = subChunkBuffer("Y");
        appendTo(y).append(x);
        appendTo(x).append(y);
        assertEquals("XYX", x.toString());
        // y still contains x as a live sub-buffer
        assertEquals("YXYX", y.toString());
    }

    @Test
    public void appendableSnapshotsBufferContainingTheDestinationThroughEncodedAppenderWriter() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        StreamCharBuffer y = subChunkBuffer("Y");
        encodedAppendTo(y).append(x);
        encodedAppendTo(x).append(y);
        assertEquals("XYX", x.toString());
        assertEquals("YXYX", y.toString());
    }

    @Test
    public void appendableSnapshotIncludesUnflushedDestinationContent() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        StreamCharBuffer y = subChunkBuffer("Y");
        appendTo(y).append(x);
        appendTo(x).append("1").append(y);
        assertEquals("X1YX1", x.toString());
    }

    @Test
    public void appendableSnapshotsLongerChainContainingTheDestination() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        StreamCharBuffer y = subChunkBuffer("Y");
        StreamCharBuffer z = subChunkBuffer("Z");
        appendTo(y).append(x);
        appendTo(z).append(y);
        appendTo(x).append(z);
        assertEquals("XZYX", x.toString());
        assertEquals("YXZYX", y.toString());
        assertEquals("ZYXZYX", z.toString());
    }

    @Test
    public void repeatedCapturedBufferContributesEveryOccurrenceToTheSnapshot() throws IOException {
        StreamCharBuffer part = new StreamCharBuffer();
        part.setPreferSubChunkWhenWritingToOtherBuffer(true);
        part.getWriter().write("X");
        StreamCharBuffer page = new StreamCharBuffer();
        page.setPreferSubChunkWhenWritingToOtherBuffer(true);
        Appendable output = new GrailsPrintWriter(page.getWriter());
        output.append(part).append(part);

        Appendable destination = new GrailsPrintWriter(part.getWriter());
        destination.append(page);
        assertEquals("XXX", part.toString());
    }

    @Test
    public void repeatedCapturedBufferContributesEveryOccurrenceThroughEncodedAppenderWriter() throws IOException {
        StreamCharBuffer part = subChunkBuffer("X");
        StreamCharBuffer page = subChunkBuffer("");
        encodedAppendTo(page).append(part).append('|').append(part).append('|').append(part);

        encodedAppendTo(part).append(page);
        assertEquals("XX|X|X", part.toString());
        assertEquals("XX|X|X|XX|X|X|XX|X|X", page.toString());
    }

    @Test
    public void repeatedNestedBuffersContributeEveryOccurrenceToTheSnapshot() throws IOException {
        StreamCharBuffer a = subChunkBuffer("a");
        StreamCharBuffer b = subChunkBuffer("b");
        StreamCharBuffer c = subChunkBuffer("c");
        appendTo(b).append(a).append(a);
        appendTo(c).append(b).append(b);

        appendTo(a).append(c);
        // the live references see the extended destination in every occurrence
        String newA = "a" + "cbaabaa";
        String newB = "b" + newA + newA;
        String newC = "c" + newB + newB;
        assertEquals(newA.length(), a.size());
        assertEquals(newB.length(), b.size());
        assertEquals(newC.length(), c.size());
        assertEquals(newA, a.toString());
        assertEquals(newB, b.toString());
        assertEquals(newC, c.toString());
    }

    @Test
    public void sizeTracksChangesInEveryOccurrenceOfRepeatedSubBuffer() throws IOException {
        StreamCharBuffer part = subChunkBuffer("X");
        StreamCharBuffer page = new StreamCharBuffer();
        appendTo(page).append(part).append('|').append(part);
        assertEquals(3, page.size());

        part.getWriter().write("YZ");
        part.getWriter().flush();
        assertEquals(7, page.size());
        assertEquals("XYZ|XYZ", page.clone().toString());
        assertEquals("XYZ|XYZ", new String(page.toCharArray()));
        assertEquals("XYZ|XYZ", page.toString());
    }

    @Test
    public void repeatedSubBufferIsRefreshedInEveryEncoding() throws IOException {
        StreamCharBuffer part = subChunkBuffer("<");
        StreamCharBuffer page = new StreamCharBuffer();
        new GrailsPrintWriter(page.getWriterForEncoder(new HTMLEncoder(), null)).append((CharSequence) part);
        appendTo(page).append(part);
        assertEquals("&lt;<".length(), page.size());

        part.getWriter().write("&");
        part.getWriter().flush();
        assertEquals("&lt;&amp;<&".length(), page.size());
        assertEquals("&lt;&amp;<&", page.toString());
    }

    @Test
    public void removingReaderSubtractsOnlyTheOccurrencesThatWereRead() throws IOException {
        StreamCharBuffer part = subChunkBuffer("ab");
        StreamCharBuffer page = new StreamCharBuffer();
        appendTo(page).append(part).append('|').append(part);

        Reader reader = page.getReader(true);
        char[] chars = new char[2];
        assertEquals(2, reader.read(chars));
        assertEquals("ab", new String(chars));
        assertEquals("|ab".length(), page.size());
        assertEquals("|ab", IOUtils.toString(reader));
        assertEquals(0, page.size());
    }

    @Test
    public void appendableWritesToSeparateDestinationExactlyOnce() throws IOException {
        StreamCharBuffer source = subChunkBuffer("Y");
        appendTo(source).append(subChunkBuffer("X"));

        StreamCharBuffer direct = new StreamCharBuffer();
        appendTo(direct).append(source);
        assertEquals("YX", direct.toString());

        StreamCharBuffer encoded = new StreamCharBuffer();
        encodedAppendTo(encoded).append(source);
        assertEquals("YX", encoded.toString());

        assertEquals("YX", source.toString());
    }

    @Test
    public void appendableEncodesSubBufferAroundTheSubChunkSizeLimit() throws IOException {
        for (int length : new int[] {511, 512, 513, 2000}) {
            StreamCharBuffer body = subChunkBuffer("<".repeat(length));
            StreamCharBuffer page = new StreamCharBuffer();
            new GrailsPrintWriter(page.getWriterForEncoder(new HTMLEncoder(), null)).append((CharSequence) body);
            assertEquals("&lt;".length() * length, page.size());
            assertEquals("&lt;".repeat(length), page.toString());
        }
    }

    @Test
    public void largeBufferIsCopiedWhenSubBuffersAreNotAllowed() throws IOException {
        StreamCharBuffer source = new StreamCharBuffer();
        source.getWriter().write("x".repeat(600));
        StreamCharBuffer target = new StreamCharBuffer();
        target.setAllowSubBuffers(false);
        source.writeTo(target.getWriter());
        source.getWriter().write("later");
        source.getWriter().flush();
        assertEquals("x".repeat(600), target.toString());
    }

    @Test
    public void writeSnapshotsBufferThatAlreadyContainsTheAppendDestination() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        StreamCharBuffer y = subChunkBuffer("Y");
        appendTo(y).append(x);
        new GrailsPrintWriter(x.getWriter()).write(y);
        x.getWriter().flush();
        assertEquals("XYX", x.toString());
        assertEquals("YXYX", y.toString());
    }

    @Test
    public void writeToSnapshotsBufferThatAlreadyContainsTheDestination() throws IOException {
        for (boolean encoded : new boolean[] {false, true}) {
            StreamCharBuffer x = subChunkBuffer("X");
            StreamCharBuffer y = subChunkBuffer("Y");
            StreamCharBuffer z = subChunkBuffer("Z");
            appendTo(y).append(x);
            appendTo(z).append(y);
            z.writeTo(encoded ? x.getWriterForEncoder(null, null) : x.getWriter());
            x.getWriter().flush();
            assertEquals("XZYX", x.toString());
            assertEquals("YXZYX", y.toString());
            assertEquals("ZYXZYX", z.toString());
        }
    }

    @Test
    public void writeToEmptiesTheSourceThatContainsTheDestination() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        StreamCharBuffer y = subChunkBuffer("Y");
        appendTo(y).append(x);
        y.writeTo(x.getWriter(), true, true);
        assertEquals("XYX", x.toString());
        assertTrue(y.isEmpty());
        assertEquals("", y.toString());
    }

    @Test
    public void streamCharBufferWriterSnapshotsBufferContainingItsOwnBuffer() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        StreamCharBuffer y = subChunkBuffer("<");
        appendTo(y).append(x);
        ((StreamCharBuffer.StreamCharBufferWriter) x.getWriter()).write(y, List.<Encoder>of(new HTMLEncoder()));
        x.getWriter().flush();
        assertEquals("X&lt;X", x.toString());
        assertEquals("<X&lt;X", y.toString());
    }

    @Test
    public void writingBufferDirectlyToItselfIsRejected() throws IOException {
        StreamCharBuffer x = subChunkBuffer("X");
        appendTo(x).append(subChunkBuffer("Y"));
        assertThrows(IllegalArgumentException.class, () -> x.writeTo(x.getWriter()));
        assertThrows(IllegalArgumentException.class, () -> x.writeTo(x.getWriterForEncoder(null, null)));
        assertThrows(IllegalArgumentException.class, () -> x.writeTo(streamingEncoderWriter(x)));
        assertEquals("XY", x.toString());
    }

    @Test
    public void appendableSnapshotsSelfAppendThroughStreamingEncoderEncodedAppender() throws IOException {
        for (int length : new int[] {1, 2000}) {
            StreamCharBuffer x = subChunkBuffer("<".repeat(length));
            new GrailsPrintWriter(streamingEncoderWriter(x)).append((CharSequence) x);
            assertEquals("<".repeat(length) + "&lt;".repeat(length), x.toString());
        }
    }

    @Test
    public void appendableSnapshotsContainingBufferThroughStreamingEncoderEncodedAppender() throws IOException {
        StreamCharBuffer x = subChunkBuffer("<");
        StreamCharBuffer y = subChunkBuffer("&");
        appendTo(y).append(x);
        new GrailsPrintWriter(streamingEncoderWriter(x)).append((CharSequence) y);
        x.getWriter().flush();
        assertEquals("<&amp;&lt;", x.toString());
        assertEquals("&<&amp;&lt;", y.toString());
    }

    @Test
    public void linkedSnapshotIsReadExactlyOnce() throws IOException {
        String text = "0123456789".repeat(200);
        StreamCharBuffer x = subChunkBuffer(text);
        appendTo(x).append(x);
        assertReads(text + text, x.getReader());
        assertReads(text, subChunkBuffer(text).clone().getReader());
    }

    @Test
    public void removingReaderKeepsUnreadPartOfEveryKindOfChunk() throws IOException {
        String large = "0123456789".repeat(60);
        HTMLEncoder html = new HTMLEncoder();
        String expected = "ab|ab" + large + "&lt;cd&gt;<cd>&amp;" + "tail";
        for (int bufferSize : new int[] {1, 2, 3, 7, 64, 1000}) {
            StreamCharBuffer part = subChunkBuffer("ab");
            StreamCharBuffer page = new StreamCharBuffer(4);
            appendTo(page).append(part).append('|').append(part);
            page.getWriter().write(large);
            StreamCharBuffer encodedPart = subChunkBuffer("<cd>");
            new GrailsPrintWriter(page.getWriterForEncoder(html, null)).append((CharSequence) encodedPart);
            appendTo(page).append(encodedPart);
            page.getWriterForEncoder(html, null).write("&");
            page.getWriter().write("tail");

            Reader reader = page.getReader(true);
            char[] chars = new char[bufferSize];
            int position = 0;
            int count;
            while ((count = reader.read(chars)) != -1) {
                assertEquals(expected.substring(position, position + count), new String(chars, 0, count));
                position += count;
                assertRemaining(expected.substring(position), page);
            }
            assertEquals(expected.length(), position);
            // the source buffers aren't modified
            assertEquals("ab", part.toString());
            assertEquals("<cd>", encodedPart.toString());
        }
    }

    @Test
    public void removingReaderKeepsUnreadPartOfCachedContent() throws IOException {
        HTMLEncoder html = new HTMLEncoder();
        for (boolean cacheString : new boolean[] {true, false}) {
            StreamCharBuffer page = new StreamCharBuffer();
            page.getWriterForEncoder(html, null).write("<");
            page.getWriter().write("<>");
            if (cacheString) {
                assertEquals("&lt;<>", page.toString());
            } else {
                assertEquals("&lt;<>", new String(page.toCharArray()));
            }
            Reader reader = page.getReader(true);
            assertEquals('&', reader.read());
            assertRemaining("lt;<>", page);
            assertEquals("lt;&lt;&gt;", page.encodeToBuffer(html).toString());
            assertEquals(3, reader.skip(3));
            assertRemaining("<>", page);
            assertEquals("&lt;&gt;", page.encodeToBuffer(html).toString());
            assertEquals('<', reader.read());
            assertRemaining(">", page);
            assertEquals('>', reader.read());
            assertRemaining("", page);
        }
    }

    @Test
    public void partiallyRemovedSubBufferFollowsChangesOfItsSource() throws IOException {
        StreamCharBuffer part = subChunkBuffer("abc");
        StreamCharBuffer page = new StreamCharBuffer();
        appendTo(page).append(part).append('|');
        Reader reader = page.getReader(true);
        assertEquals('a', reader.read());
        assertEquals(3, page.size());

        part.getWriter().write("d");
        part.getWriter().flush();
        assertRemaining("bcd|", page);
        assertFalse(page.isSizeLarger(5));
        assertTrue(page.isSizeLarger(3));
        // a new reader continues from the start of the unread content
        assertEquals("bcd|", IOUtils.toString(page.getReader()));
        assertEquals("bcd|", IOUtils.toString(page.getReader(true)));
        assertRemaining("", page);
    }

    @Test
    public void removingReaderFindsContentWrittenAfterPartialRead() throws IOException {
        String large = "0123456789".repeat(60);
        StreamCharBuffer page = new StreamCharBuffer();
        Reader reader = page.getReader(true);
        page.getWriter().write("abc");
        assertEquals('a', reader.read());
        // moves the unread chars to a chunk
        page.getWriter().write(large);
        appendTo(page).append(subChunkBuffer("X"));
        assertRemaining("bc" + large + "X", page);
        assertEquals("bc" + large + "X", IOUtils.toString(reader));
        assertRemaining("", page);

        appendTo(page).append(subChunkBuffer("Y")).append('Z');
        assertRemaining("YZ", page);
        assertEquals("YZ", IOUtils.toString(reader));
        assertRemaining("", page);
    }

    @Test
    public void encodingCanChangeAfterAppendingSubBuffer() throws IOException {
        StreamCharBuffer page = new StreamCharBuffer();
        page.getWriterForEncoder(new RawCodec(), null).write("<b>");
        appendTo(page).append(subChunkBuffer("X"));
        GrailsPrintWriter encodingWriter = new GrailsPrintWriter(page.getWriterForEncoder(new HTMLEncoder(), null));
        encodingWriter.write("<");
        assertFalse(encodingWriter.checkError());
        assertEquals("<b>X&lt;", page.toString());
    }

    @Test
    public void appendableHonoursRegisteredEncodingOfCachedString() throws IOException {
        HTMLEncoder html = new HTMLEncoder();
        EncodingStateRegistry registry = new DefaultEncodingStateRegistry();
        StreamCharBuffer body = subChunkBuffer("&lt;a&gt;");
        registry.registerEncodedWith(html, body.toString());
        StreamCharBuffer page = new StreamCharBuffer();
        new GrailsPrintWriter(page.getWriterForEncoder(html, registry)).append((CharSequence) body);
        assertEquals("&lt;a&gt;", page.toString());
    }

    @Test
    public void appendableHonoursRegisteredEncodingOfStringChunk() throws IOException {
        EncodingStateRegistry registry = new DefaultEncodingStateRegistry();
        String markup = "<b>x</b>".repeat(64);
        assertEquals(512, markup.length());
        StreamCharBuffer body = subChunkBuffer(markup);
        registry.registerEncodedWith(new RawCodec(), markup);
        StreamCharBuffer page = new StreamCharBuffer();
        new GrailsPrintWriter(page.getWriterForEncoder(new HTMLEncoder(), registry)).append((CharSequence) body);
        assertEquals(markup, page.toString());
    }

    @Test
    public void appendableKeepsRegisteredEncodingForEncodersAppliedLater() throws IOException {
        HTMLEncoder html = new HTMLEncoder();
        EncodingStateRegistry registry = new DefaultEncodingStateRegistry();
        StreamCharBuffer body = subChunkBuffer("&lt;a&gt;");
        registry.registerEncodedWith(html, body.toString());
        StreamCharBuffer page = new StreamCharBuffer();
        new GrailsPrintWriter(page.getWriterForEncoder(null, registry)).append((CharSequence) body);
        assertEquals("&lt;a&gt;", page.encodeToBuffer(html).toString());
    }

    @Test
    public void appendableEncodesStringThatIsNotRegisteredAndKeepsItLinked() throws IOException {
        HTMLEncoder html = new HTMLEncoder();
        EncodingStateRegistry registry = new DefaultEncodingStateRegistry();
        registry.registerEncodedWith(html, "&amp;");
        StreamCharBuffer body = subChunkBuffer("<a>");
        assertEquals("<a>", body.toString());
        StreamCharBuffer page = new StreamCharBuffer();
        new GrailsPrintWriter(page.getWriterForEncoder(html, registry)).append((CharSequence) body);
        body.getWriter().write("&");
        body.getWriter().flush();
        assertEquals("&lt;a&gt;&amp;", page.toString());
    }

    @Test
    public void encodingToWriterKeepsEncodingStatesOfPartiallyReadSubBuffer() throws IOException {
        StreamCharBuffer page = new StreamCharBuffer();
        appendTo(page).append(mixedEncodingBuffer("ab")).append('>');
        Reader reader = page.getReader(true);

        assertEquals('a', reader.read());
        assertRemaining("b&lt;<i>&amp;>", page);
        assertEquals("b&lt;&lt;i&gt;&amp;&gt;", encodeToWriter(page));

        // continues in the middle of the encoded part
        assertEquals(2, reader.skip(2));
        assertRemaining("lt;<i>&amp;>", page);
        assertEquals("lt;&lt;i&gt;&amp;&gt;", encodeToWriter(page));

        // only the last encoded part of the sub-buffer remains
        assertEquals(6, reader.skip(6));
        assertRemaining("&amp;>", page);
        assertEquals("&amp;&gt;", encodeToWriter(page));
    }

    @Test
    public void encodingToWriterKeepsEncodingStatesOfSnapshots() throws IOException {
        StreamCharBuffer source = mixedEncodingBuffer("ab");
        assertEquals("ab&lt;&lt;i&gt;&amp;", encodeToWriter(source));
        assertEquals("ab&lt;&lt;i&gt;&amp;", encodeToWriter(source.clone()));

        // a buffer appended to itself is detached, so the snapshot is copied
        for (int length : new int[] {1, 2000}) {
            String prefix = "x".repeat(length);
            StreamCharBuffer page = mixedEncodingBuffer(prefix);
            appendTo(page).append(page);
            String expected = prefix + "&lt;&lt;i&gt;&amp;";
            assertEquals(expected + expected, encodeToWriter(page));
        }
    }

    @Test
    public void appendableDoesNotFlushTheDestination() throws IOException {
        for (boolean nested : new boolean[] {false, true}) {
            StringWriter target = new StringWriter();
            BufferedWriter buffered = new BufferedWriter(target);
            Writer encodingWriter = new EncodedAppenderWriter(new WriterEncodedAppender(buffered), new HTMLEncoder(), null);
            StreamCharBuffer part = subChunkBuffer("A&B");
            if (nested) {
                StreamCharBuffer container = subChunkBuffer("");
                appendTo(container).append(part);
                part = container;
            }
            GrailsPrintWriter writer = new GrailsPrintWriter(encodingWriter);
            ((Appendable) writer).append(part);
            assertEquals("", target.toString());
            writer.flush();
            assertEquals("A&amp;B", target.toString());
        }
    }

    @Test
    public void appendableDoesNotFlushConnectedDestination() throws IOException {
        for (boolean encodedDestination : new boolean[] {false, true}) {
            StringWriter target = new StringWriter();
            BufferedWriter buffered = new BufferedWriter(target);
            Writer encodingWriter = new EncodedAppenderWriter(new WriterEncodedAppender(buffered), new HTMLEncoder(), null);
            StreamCharBuffer destination = new StreamCharBuffer(4096);
            destination.connectTo(encodingWriter);
            GrailsPrintWriter writer = new GrailsPrintWriter(
                    encodedDestination ? destination.getWriterForEncoder(null, null) : destination.getWriter());
            writer.write("P");

            String largeString = "A".repeat(1024) + "&";
            StreamCharBuffer stringPart = subChunkBuffer(largeString);
            ((Appendable) writer).append(stringPart);
            assertEquals("", target.toString());

            // Multi-chunk char[] buffer that crosses the 256-char and 1024-char thresholds
            StreamCharBuffer multiChunkPart = new StreamCharBuffer();
            multiChunkPart.setPreferSubChunkWhenWritingToOtherBuffer(true);
            StringBuilder multiChunkExpected = new StringBuilder();
            for (int i = 0; i < 2049; i++) {
                multiChunkPart.getWriter().write('B');
                multiChunkExpected.append('B');
            }
            ((Appendable) writer).append(multiChunkPart);
            assertEquals("", target.toString());

            // Preserves already-encoded chunks without double-encoding on flush
            StreamCharBuffer encodedPart = subChunkBuffer("");
            encodedPart.getWriterForEncoder(new HTMLEncoder(), null).write("<");
            ((Appendable) writer).append(encodedPart);
            assertEquals("", target.toString());

            writer.flush();
            assertEquals("P" + "A".repeat(1024) + "&amp;" + multiChunkExpected + "&lt;", target.toString());
        }
    }

    @Test
    public void appendableOverflowingConnectedDestinationDoesNotFlush() throws IOException {
        for (int growPercent : new int[] {100, 0}) {
            for (boolean encodedDestination : new boolean[] {false, true}) {
                // Case 1: 1-char prefix + 4096-char char[] source overflowing 4096-char destination
                StringWriter target1 = new StringWriter();
                BufferedWriter buffered1 = new BufferedWriter(target1);
                Writer encodingWriter1 = new EncodedAppenderWriter(new WriterEncodedAppender(buffered1), new HTMLEncoder(), null);
                StreamCharBuffer destination1 = new StreamCharBuffer(4096, growPercent, 4096);
                destination1.connectTo(encodingWriter1);
                GrailsPrintWriter writer1 = new GrailsPrintWriter(
                        encodedDestination ? destination1.getWriterForEncoder(null, null) : destination1.getWriter());
                writer1.write("P");

                StreamCharBuffer part1 = new StreamCharBuffer();
                part1.setPreferSubChunkWhenWritingToOtherBuffer(true);
                part1.getWriter().write(("A".repeat(4095) + "&").toCharArray());
                ((Appendable) writer1).append(part1);
                assertEquals("", target1.toString());
                writer1.flush();
                assertEquals("P" + "A".repeat(4095) + "&amp;", target1.toString());

                // Case 2: 3500-char prefix + 600-char char[] source overflowing 4096-char destination
                StringWriter target2 = new StringWriter();
                BufferedWriter buffered2 = new BufferedWriter(target2);
                Writer encodingWriter2 = new EncodedAppenderWriter(new WriterEncodedAppender(buffered2), new HTMLEncoder(), null);
                StreamCharBuffer destination2 = new StreamCharBuffer(4096, growPercent, 4096);
                destination2.connectTo(encodingWriter2);
                GrailsPrintWriter writer2 = new GrailsPrintWriter(
                        encodedDestination ? destination2.getWriterForEncoder(null, null) : destination2.getWriter());
                for (int i = 0; i < 7; i++) {
                    writer2.write("P".repeat(500));
                }

                StreamCharBuffer part2 = new StreamCharBuffer();
                part2.setPreferSubChunkWhenWritingToOtherBuffer(true);
                part2.getWriter().write(("A".repeat(599) + "&").toCharArray());
                ((Appendable) writer2).append(part2);
                assertEquals("", target2.toString());
                writer2.flush();
                assertEquals("P".repeat(3500) + "A".repeat(599) + "&amp;", target2.toString());
            }
        }
    }

    @Test
    public void appendableEncodesAgainWhenTheDestinationIgnoresEncodingStates() throws IOException {
        HTMLEncoder html = new HTMLEncoder();
        for (boolean allowSubBuffers : new boolean[] {true, false}) {
            StreamCharBuffer encodedPart = subChunkBuffer("");
            encodedPart.getWriterForEncoder(html, null).write("A&B");
            assertEquals("A&amp;amp;B", appendIgnoringEncodingStates(encodedPart, allowSubBuffers));

            // the encoding of the linked part is pending
            StreamCharBuffer container = subChunkBuffer("");
            new GrailsPrintWriter(container.getWriterForEncoder(html, null)).append((CharSequence) subChunkBuffer("A&B"));
            assertEquals("A&amp;amp;B", appendIgnoringEncodingStates(container, allowSubBuffers));

            assertEquals("A&amp;B", appendIgnoringEncodingStates(subChunkBuffer("A&B"), allowSubBuffers));
        }
    }

    @Test
    public void bufferIsWrittenWithoutEncoderWhenEncodingStatesAreIgnored() throws IOException {
        for (boolean allowSubBuffers : new boolean[] {true, false}) {
            HTMLEncoder html = new HTMLEncoder();
            StreamCharBuffer container = subChunkBuffer("<");
            new GrailsPrintWriter(container.getWriterForEncoder(html, null)).append((CharSequence) subChunkBuffer("&"));
            StreamCharBuffer page = new StreamCharBuffer();
            page.setAllowSubBuffers(allowSubBuffers);
            page.getWriterForEncoder(html, null, true).write("&");
            // shares the appender that ignores the encoding states
            appendTo(page).append(container);
            assertEquals("&amp;<&amp;", page.toString());
        }
    }

    private static String appendIgnoringEncodingStates(StreamCharBuffer part, boolean allowSubBuffers) throws IOException {
        StreamCharBuffer page = new StreamCharBuffer();
        page.setAllowSubBuffers(allowSubBuffers);
        Appendable layout = new GrailsPrintWriter(page.getWriterForEncoder(new HTMLEncoder(), null, true));
        layout.append(part);
        return page.toString();
    }

    @Test
    public void appendableSnapshotsBufferThatCannotNotifyItsParent() throws IOException {
        for (int length : new int[] {3, 2000}) {
            String content = "abc".repeat(length).substring(0, length);
            for (boolean encoded : new boolean[] {false, true}) {
                for (boolean flush : new boolean[] {false, true}) {
                    StreamCharBuffer original = new StreamCharBuffer();
                    original.getWriter().write(content);
                    StreamCharBuffer part = original.clone();
                    part.setPreferSubChunkWhenWritingToOtherBuffer(true);
                    StreamCharBuffer page = new StreamCharBuffer();
                    Appendable layout = new GrailsPrintWriter(encoded ?
                            page.getWriterForEncoder(new HTMLEncoder(), null) : page.getWriter());
                    layout.append(part);
                    assertEquals(length, page.size());

                    part.getWriter().write("de");
                    if (flush) {
                        part.getWriter().flush();
                    }
                    assertEquals(length, page.size());
                    assertEquals(content, page.toString());
                    assertEquals(content + "de", part.toString());
                }
            }
        }
    }

    @Test
    public void writeSnapshotsBufferThatCannotNotifyItsParent() throws IOException {
        for (int length : new int[] {3, 2000}) {
            StreamCharBuffer part = subChunkBuffer("x".repeat(length)).clone();
            StreamCharBuffer page = new StreamCharBuffer();
            part.writeTo(page.getWriter());
            assertEquals(length, page.size());
            part.getWriter().write("de");
            part.getWriter().flush();
            assertEquals("x".repeat(length), page.toString());
        }
    }

    @Test
    public void appendableSnapshotOfCloneKeepsEncodingStates() throws IOException {
        StreamCharBuffer part = mixedEncodingBuffer("ab").clone();
        part.setPreferSubChunkWhenWritingToOtherBuffer(true);
        StreamCharBuffer page = new StreamCharBuffer();
        new GrailsPrintWriter(page.getWriterForEncoder(new HTMLEncoder(), null)).append((CharSequence) part);
        assertEquals("ab&lt;&lt;i&gt;&amp;", page.toString());
    }

    @Test
    public void openRemovingReaderFollowsSubBufferGrowingAcrossChunks() throws IOException {
        for (int chunkSize : new int[] {1, 2, 3, 4, 5, 512}) {
            for (String added : new String[] {"d", "de", "defghijklmnop", "y".repeat(2000)}) {
                String initial = chunkSize < 5 ? "abc" : "a" + "x".repeat(chunkSize - 2);
                StreamCharBuffer part = new StreamCharBuffer(chunkSize);
                part.setPreferSubChunkWhenWritingToOtherBuffer(true);
                part.getWriter().write(initial);
                StreamCharBuffer page = new StreamCharBuffer();
                appendTo(page).append(part).append('|');

                Reader reader = page.getReader(true);
                assertEquals('a', reader.read());
                part.getWriter().write(added);
                part.getWriter().flush();
                String expected = initial.substring(1) + added + "|";
                assertRemaining(expected, page);
                StringWriter target = new StringWriter();
                assertEquals(expected.length(), reader.transferTo(target));
                assertEquals(expected, target.toString());
                assertRemaining("", page);
                assertEquals(initial + added, part.toString());
            }
        }
    }

    @Test
    public void openReaderFollowsEveryGrowthOfSubBuffer() throws IOException {
        HTMLEncoder html = new HTMLEncoder();
        for (boolean encoded : new boolean[] {false, true}) {
            for (boolean remove : new boolean[] {false, true}) {
                StreamCharBuffer part = new StreamCharBuffer(4);
                part.setPreferSubChunkWhenWritingToOtherBuffer(true);
                part.getWriter().write("<0>");
                StreamCharBuffer page = new StreamCharBuffer(4);
                new GrailsPrintWriter(encoded ? page.getWriterForEncoder(html, null) : page.getWriter()).append((CharSequence) part);
                page.getWriter().write("|");

                StringBuilder source = new StringBuilder("<0>");
                StringBuilder actual = new StringBuilder();
                Reader reader = page.getReader(remove);
                for (int i = 1; i <= 40; i++) {
                    actual.append((char) reader.read());
                    // alternates the kinds of the chunks in the sub-buffer
                    String added = i % 8 == 0 ? ("<" + i + ">").repeat(200) : "<" + i + ">";
                    if (i % 5 == 0) {
                        appendTo(part).append(subChunkBuffer(added));
                    } else {
                        part.getWriter().write(added);
                    }
                    part.getWriter().flush();
                    source.append(added);
                    String expected = (encoded ? html.encode(source).toString() : source.toString()) + "|";
                    if (remove) {
                        assertRemaining(expected.substring(actual.length()), page);
                    } else {
                        assertRemaining(expected, page);
                    }
                    assertEquals(expected.substring(0, actual.length()), actual.toString());
                }
                actual.append(IOUtils.toString(reader));
                assertEquals((encoded ? html.encode(source).toString() : source.toString()) + "|", actual.toString());
                assertRemaining(remove ? "" : actual.toString(), page);
            }
        }
    }

    @Test
    public void openReaderFollowsUnflushedGrowthOfSubBuffer() throws IOException {
        for (boolean remove : new boolean[] {false, true}) {
            StreamCharBuffer part = new StreamCharBuffer(4);
            part.setPreferSubChunkWhenWritingToOtherBuffer(true);
            part.getWriter().write("abc");
            StreamCharBuffer page = new StreamCharBuffer();
            appendTo(page).append(part).append('|');
            Reader reader = page.getReader(remove);
            assertEquals('a', reader.read());
            part.getWriter().write("de");
            assertEquals("bcde|", IOUtils.toString(reader));
        }
    }

    @Test
    public void openReaderFollowsReplacedContentOfSubBuffer() throws IOException {
        StreamCharBuffer part = new StreamCharBuffer(4);
        part.setPreferSubChunkWhenWritingToOtherBuffer(true);
        part.getWriter().write("abcdefg");
        StreamCharBuffer page = new StreamCharBuffer();
        appendTo(page).append(part).append('|');
        Reader reader = page.getReader(true);
        char[] chars = new char[5];
        assertEquals(5, reader.read(chars));
        part.clear();
        part.getWriter().write("0123456789");
        part.getWriter().flush();
        assertRemaining("56789|", page);
        assertEquals("56789|", IOUtils.toString(reader));
        assertRemaining("", page);
    }

    @Test
    public void openReaderFindsContentMovedToChunksInOrder() throws IOException {
        String large = "0123456789".repeat(60);
        StreamCharBuffer buffer = new StreamCharBuffer(8);
        Reader reader = buffer.getReader();
        buffer.getWriter().write("abc");
        assertEquals('a', reader.read());
        buffer.getWriter().write(large);
        buffer.getWriter().write("de");
        assertEquals("bc" + large + "de", IOUtils.toString(reader));
        buffer.getWriter().write("f");
        buffer.getWriter().write(large);
        buffer.getWriter().write("g");
        assertEquals("f" + large + "g", IOUtils.toString(reader));
    }

    @Test
    public void readerContinuesAfterSubBufferAtTheEndOfTheContent() throws IOException {
        StreamCharBuffer page = new StreamCharBuffer();
        Reader reader = page.getReader();
        appendTo(page).append(subChunkBuffer("abc"));
        assertEquals("abc", IOUtils.toString(reader));
        page.getWriter().write("d");
        assertEquals("d", IOUtils.toString(reader));
        appendTo(page).append(subChunkBuffer("ef")).append('g');
        assertEquals("efg", IOUtils.toString(reader));
        assertEquals("abcdefg", page.toString());
    }

    /**
     * @return a buffer with the content prefix + "&amp;lt;&lt;i&gt;&amp;amp;", where the entities have been HTML encoded already
     */
    private static StreamCharBuffer mixedEncodingBuffer(String prefix) throws IOException {
        StreamCharBuffer buffer = subChunkBuffer(prefix);
        Writer htmlWriter = buffer.getWriterForEncoder(new HTMLEncoder(), null);
        htmlWriter.write("<");
        buffer.getWriter().write("<i>");
        htmlWriter.write("&");
        return buffer;
    }

    private static String encodeToWriter(StreamCharBuffer buffer) throws IOException {
        StringWriter writer = new StringWriter();
        buffer.encodeTo(writer, new EncodesToWriterAdapter(new HTMLEncoder()));
        return writer.toString();
    }

    private static Writer streamingEncoderWriter(StreamCharBuffer buffer) {
        EncodedAppender appender = ((EncodedAppenderFactory) buffer.getWriter()).getEncodedAppender();
        List<StreamingEncoder> encoders = List.of(new RawCodec(), new HTMLEncoder());
        return new EncodedAppenderWriter(ChainedEncoders.chainAllButLastEncoders(appender, encoders), null, null);
    }

    private static void assertRemaining(String expected, StreamCharBuffer buffer) throws IOException {
        assertEquals(expected.length(), buffer.size());
        assertEquals(expected.isEmpty(), buffer.isEmpty());
        assertEquals(expected, buffer.toString());
        assertEquals(expected, new String(buffer.toCharArray()));
        assertEquals(expected, buffer.clone().toString());
        assertEquals(expected, buffer.writeTo(new StringWriter()).toString());
    }

    private static void assertReads(String expected, Reader reader) throws IOException {
        char[] chars = new char[expected.length() + 1];
        int length = 0;
        int count;
        while (length < chars.length && (count = reader.read(chars, length, chars.length - length)) != -1) {
            length += count;
        }
        assertEquals(expected, new String(chars, 0, length));
    }

    private static StreamCharBuffer subChunkBuffer(String content) throws IOException {
        StreamCharBuffer buffer = new StreamCharBuffer();
        buffer.setPreferSubChunkWhenWritingToOtherBuffer(true);
        buffer.getWriter().write(content);
        return buffer;
    }

    private static Appendable appendTo(StreamCharBuffer buffer) {
        return new GrailsPrintWriter(buffer.getWriter());
    }

    private static Appendable encodedAppendTo(StreamCharBuffer buffer) {
        return new GrailsPrintWriter(buffer.getWriterForEncoder(null, null));
    }

    @Test
    public void testSubStreamCharBuffer() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.write("12345".toCharArray());
        writer.write("!");
        StreamCharBuffer charBuffer2 = new StreamCharBuffer(3);
        charBuffer2.setPreferSubChunkWhenWritingToOtherBuffer(true);
        Writer writer2=charBuffer2.getWriter();
        writer2.write(">OOOOO<");
        charBuffer2.writeTo(writer);
        writer.write("1234567");
        writer.write("ABCDE");
        writer.write("67890".toCharArray());
        writer.close();
        assertEquals("ABCDE12345!>OOOOO<1234567ABCDE67890", IOUtils.toString(charBuffer.getReader()));
        assertEquals("ABCDE12345!>OOOOO<1234567ABCDE67890", IOUtils.toString(charBuffer.getReader()));
        assertEquals(35, charBuffer.size());
        writer2.write("-----");
        assertEquals(35, charBuffer.size());
        writer2.flush();
        assertEquals(40, charBuffer.size());
        assertEquals("ABCDE12345!>OOOOO<-----1234567ABCDE67890", charBuffer.toString());
        assertEquals("ABCDE12345!>OOOOO<-----1234567ABCDE67890", IOUtils.toString(charBuffer.getReader()));
    }

    @Test
    public void testReaderWithStringArrays() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer(10);
        charBuffer.setSubStringChunkMinSize(6);
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.write("12345".toCharArray());
        writer.write("!");
        writer.write("1234567");
        writer.write("ABCDE");
        writer.write("67890".toCharArray());
        writer.close();
        assertEquals("ABCDE12345!1234567ABCDE67890", IOUtils.toString(charBuffer.getReader()));
        assertEquals("ABCDE12345!1234567ABCDE67890", IOUtils.toString(charBuffer.getReader()));
        assertEquals(28, charBuffer.size());
    }

    @Test
    public void testStringCharArrays() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.write("12345".toCharArray());
        writer.write("ABCDE");
        writer.write("ABCDE");
        writer.write("67890".toCharArray());
        writer.close();
        assertEquals(25, charBuffer.size());
        assertEquals("ABCDE12345ABCDEABCDE67890", charBuffer.toString());
        assertEquals(25, charBuffer.size());
    }

    @Test
    public void testWritingStringBuilder() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer(10,0,10);
        Writer writer=charBuffer.getWriter();
        StringBuilder sb=new StringBuilder("ABCDE12345ABCDEABCDE67890");
        writer.append(sb);
        writer.close();
        assertEquals(25, charBuffer.size());
        assertEquals("ABCDE12345ABCDEABCDE67890", charBuffer.toString());

        assertEquals(25, charBuffer.size());
    }

    @Test
    public void testWritingStringBuffer() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer(10,0,10);
        Writer writer=charBuffer.getWriter();
        StringBuffer sb=new StringBuffer("ABCDE12345ABCDEABCDE67890");
        writer.append(sb);
        writer.close();
        assertEquals(25, charBuffer.size());
        assertEquals("ABCDE12345ABCDEABCDE67890", charBuffer.toString());

        assertEquals(25, charBuffer.size());
    }

    @Test
    public void testWritingStringBuilder2() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer(100,0,100);
        Writer writer=charBuffer.getWriter();
        StringBuilder sb=new StringBuilder("ABCDE12345ABCDEABCDE67890");
        writer.append(sb);
        writer.close();
        assertEquals(25, charBuffer.size());
        assertEquals("ABCDE12345ABCDEABCDE67890", charBuffer.toString());

        assertEquals(25, charBuffer.size());
    }

    @Test
    public void testWritingStringBuffer2() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer(100,0,100);
        Writer writer=charBuffer.getWriter();
        StringBuffer sb=new StringBuffer("ABCDE12345ABCDEABCDE67890");
        writer.append(sb);
        writer.close();
        assertEquals(25, charBuffer.size());
        assertEquals("ABCDE12345ABCDEABCDE67890", charBuffer.toString());

        assertEquals(25, charBuffer.size());
    }

    @Test
    public void testStringCharArraysWriteTo() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        charBuffer.setSubStringChunkMinSize(0);
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.write("12345".toCharArray());
        writer.write("ABCDE");
        writer.write("ABCDE");
        writer.write("67890".toCharArray());
        writer.close();
        assertEquals(25, charBuffer.size());
        StringWriter sw=new StringWriter();
        charBuffer.writeTo(sw);
        assertEquals("ABCDE12345ABCDEABCDE67890", sw.toString());

        assertEquals(25, charBuffer.size());
    }

    @Test
    public void testStringCharArraysWriteTo2() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        charBuffer.setSubStringChunkMinSize(10000);
        Writer writer=charBuffer.getWriter();
        writer.write("ABCDE");
        writer.write("12345".toCharArray());
        writer.write("ABCDE");
        writer.write("ABCDE");
        writer.write("67890".toCharArray());
        writer.close();
        assertEquals(25, charBuffer.size());
        StringWriter sw=new StringWriter();
        charBuffer.writeTo(sw);
        assertEquals("ABCDE12345ABCDEABCDE67890", sw.toString());

        assertEquals(25, charBuffer.size());
    }

    @Test
    public void testToString() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        Writer writer=charBuffer.getWriter();
        writer.write("Hello world!");
        writer.close();
        //assertEquals(0, charBuffer.filledChunkCount());
        String str=charBuffer.toString();
        assertEquals("Hello world!", str);

        assertEquals(12, charBuffer.size());
    }

    @Test
    public void testToCharArray() throws IOException {
        StreamCharBuffer charBuffer = createTestInstance();
        char[] result = charBuffer.toCharArray();
        assertArrayEquals(testbuffer, result);

        assertEquals(testbuffer.length, charBuffer.size());
    }

    @Test
    public void testToReader() throws IOException {
        StreamCharBuffer charBuffer = createTestInstance();
        Reader input = charBuffer.getReader();
        CharArrayWriter charsOut = new CharArrayWriter(charBuffer
                .size());
        copy(input, charsOut, 2048);
        char[] result = charsOut.toCharArray();
        assertArrayEquals(testbuffer, result);

        assertEquals(testbuffer.length, charBuffer.size());
    }

    @Test
    public void testToReaderOneByOne() throws IOException {
        StreamCharBuffer charBuffer = createTestInstance();
        Reader input = charBuffer.getReader();
        CharArrayWriter charsOut = new CharArrayWriter(charBuffer
                .size());
        copyOneByOne(input, charsOut);
        char[] result = charsOut.toCharArray();
        assertTrue(Arrays.equals(testbuffer, result));

        assertEquals(testbuffer.length, charBuffer.size());
    }

    @Test
    public void testWriteTo() throws IOException {
        StreamCharBuffer charBuffer = createTestInstance();
        CharArrayWriter charsWriter = new CharArrayWriter(charBuffer
                .size());
        charBuffer.writeTo(charsWriter);
        char[] result = charsWriter.toCharArray();
        assertArrayEquals(testbuffer, result);

        assertEquals(testbuffer.length, charBuffer.size());
    }

    @Test
    public void testReadWrite() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer();
        Writer writer=buf.getWriter();
        Reader reader=buf.getReader();
        writer.write("12345");
        char[] b=new char[5];
        reader.read(b);
        assertEquals("12345", new String(b));
        StringWriter sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("", sw.toString());
        writer.write("12345");
        writer.write("12345");
        sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("1234512345", sw.toString());
    }

    @Test
    public void testReadWriteWithChunks() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(5);
        Writer writer=buf.getWriter();
        Reader reader=buf.getReader();
        writer.write("12345");
        char[] b=new char[5];
        reader.read(b);
        assertEquals("12345", new String(b));
        StringWriter sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("", sw.toString());
        writer.write("12345");
        writer.write("12345");
        sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("1234512345", sw.toString());
    }

    @Test
    public void testReadWriteWithChunks2() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(3);
        Writer writer=buf.getWriter();
        Reader reader=buf.getReader();
        writer.write("12345");
        char[] b=new char[5];
        reader.read(b);
        assertEquals("12345", new String(b));
        StringWriter sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("", sw.toString());
        writer.write("12345");
        writer.write("12345");
        sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("1234512345", sw.toString());
    }

    @Test
    public void testReadWriteWithChunks3() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(3);
        Writer writer=buf.getWriter();
        Reader reader=buf.getReader();
        writer.write("12345");
        char[] b=new char[5];
        reader.read(b);
        assertEquals("12345", new String(b));
        StringWriter sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("", sw.toString());
        writer.write("12345");
        writer.write("12345");
        char[] b2=new char[8];
        reader.read(b2);
        assertEquals("12345123", new String(b2));
        int len=reader.read(b2);
        assertEquals("45", new String(b2, 0, len));
        // check that buffer isn't emptied by the reader
        assertEquals("123451234512345", buf.toString());
    }

    @Test
    public void testReadWriteWithChunksRemoveAfterReading() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(3);
        doRemoveChunksAfterReadingTesting(buf);
    }

    @Test
    public void testIsEmptyAnsIsSizeLarger() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(3);
        assertEquals(true, buf.isEmpty());
        assertEquals(false, buf.isSizeLarger(0));
        assertEquals(false, buf.isSizeLarger(4));
        Writer writer=buf.getWriter();
        writer.write("12345");
        assertEquals(true, buf.isSizeLarger(4));
        assertEquals(false, buf.isSizeLarger(5));
        assertEquals(false, buf.isSizeLarger(100));
        assertEquals(true, buf.isSizeLarger(0));
        assertEquals(false, buf.isEmpty());
    }

    private void doRemoveChunksAfterReadingTesting(StreamCharBuffer buf) throws IOException {
        Writer writer=buf.getWriter();
        Reader reader=buf.getReader(true);
        writer.write("12345");
        char[] b=new char[5];
        reader.read(b);
        assertEquals("12345", new String(b));
        StringWriter sw=new StringWriter();
        IOUtils.copy(reader, sw);
        assertEquals("", sw.toString());
        writer.write("12345");
        writer.write("12345");
        char[] b2=new char[8];
        reader.read(b2);
        assertEquals("12345123", new String(b2));
        int len=reader.read(b2);
        assertEquals("45", new String(b2, 0, len));
        // check that buffer is emptied by the reader
        assertEquals("", buf.toString());
    }

    @Test
    public void testReadWriteWithChunksRemoveAfterReading2() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(3, 0);
        doRemoveChunksAfterReadingTesting(buf);
    }

    @Test
    public void testReadWriteWithChunksRemoveAfterReading3() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(1, 0);
        doRemoveChunksAfterReadingTesting(buf);
    }

    @Test
    public void testReadWriteWithChunksRemoveAfterReading4() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(1000, 0);
        doRemoveChunksAfterReadingTesting(buf);
    }

    @Test
    public void testReadWriteWithChunksRemoveAfterReading5() throws IOException {
        StreamCharBuffer buf=new StreamCharBuffer(5, 0);
        doRemoveChunksAfterReadingTesting(buf);
    }

    private int copy(Reader input, Writer output, int bufSize) throws IOException {
        char[] buffer = new char[bufSize];
        int count = 0;
        int n = 0;
        while (-1 != (n = input.read(buffer))) {
            output.write(buffer, 0, n);
            count += n;
        }
        return count;
    }

    private int copyOneByOne(Reader input, Writer output) throws IOException {
        int count = 0;
        int b;
        while (-1 != (b = input.read())) {
            output.write(b);
            count++;
        }
        return count;
    }

    private StreamCharBuffer createTestInstance() throws IOException {
        StreamCharBuffer charBuffer = new StreamCharBuffer();
        Writer output = charBuffer.getWriter();
        copyAllFromTestBuffer(output, 27);
        return charBuffer;
    }

    private void copyAllFromTestBuffer(Writer output, int partsize) throws IOException {
        int position = 0;
        int charsLeft = testbuffer.length;
        if (charsLeft < partsize) {
            partsize = charsLeft;
        }
        while (charsLeft > 0) {
            output.write(testbuffer, position, partsize);
            position += partsize;
            charsLeft -= partsize;
            if (charsLeft < partsize) {
                partsize = charsLeft;
            }
        }
    }
}
