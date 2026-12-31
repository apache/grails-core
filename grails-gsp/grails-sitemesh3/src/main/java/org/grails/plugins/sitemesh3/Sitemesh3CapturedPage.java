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
package org.grails.plugins.sitemesh3;

import java.io.IOException;
import java.io.Writer;
import java.nio.CharBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.sitemesh.content.Content;
import org.sitemesh.content.ContentChunk;
import org.sitemesh.content.ContentProperty;
import org.sitemesh.content.memory.InMemoryContent;
import org.sitemesh.tagprocessor.CharSequenceBuffer;

import org.grails.buffer.StreamCharBuffer;

/**
 * A SiteMesh 3 {@link Content} implementation that is populated by the GSP
 * capture taglib at render time. Because the capture taglib runs during GSP
 * execution, there is no need for SiteMesh to parse the response body; the
 * data is already chunked up.
 *
 * <p>Backed by an {@link InMemoryContent} so that SiteMesh content properties
 * can be traversed in the usual way (e.g. {@code head}, {@code body}, {@code
 * title}, {@code page.<name>}, {@code meta.<name>}).</p>
 */
public class Sitemesh3CapturedPage implements Content {

    public static final String REQUEST_ATTRIBUTE = Sitemesh3CapturedPage.class.getName();

    // The tags that the GSP preprocessor captures.
    private static final String[] SECTION_NAMES = {"head", "title", "meta", "body", "content", "parameter"};

    private final InMemoryContent delegate = new InMemoryContent();

    private StreamCharBuffer headBuffer;
    private StreamCharBuffer bodyBuffer;
    private StreamCharBuffer titleBuffer;
    private CharSequence titleContent;
    private StreamCharBuffer pageBuffer;
    private CharSequence renderedContent;
    private boolean parseOnReuse;

    // The open tags of the captured <body> and of each captured <meta>, without the
    // closing bracket. A <meta> that only a parser can read is recorded as null.
    private String bodyTag;
    private final List<MetaTag> capturedMetaTags = new ArrayList<>();
    private final Map<String, StreamCharBuffer> contentBuffers = new LinkedHashMap<>();
    private final Map<String, String> pageProperties = new HashMap<>();
    // Body attribute values as the markup has them, where encoding changed the original.
    private final Map<String, String> renderedProperties = new HashMap<>();

    // Volatile: a captured page can be passed to an async dispatch thread
    // (Grails 7 supports @Async controller returns and Callable-returning
    // actions). Without volatile, the JMM gives no happens-before guarantee
    // on these flags across threads.
    private volatile boolean used;
    private volatile boolean titleCaptured;
    private volatile boolean propertiesMaterialized;

    // An applyLayout can be the entire view, or just one fragment in it.
    // Keep its capture separate until the enclosing render has finished.
    private Sitemesh3CapturedPage nestedLayout;

    public void rememberLayout(Sitemesh3CapturedPage layout) {
        if (!used && layout.bodyBuffer != null && layout.renderedContent != null) {
            nestedLayout = layout;
        }
    }

    public Sitemesh3CapturedPage captureFor(CharSequence output) throws IOException {
        if (used) {
            return this;
        }
        if (nestedLayout == null || nestedLayout.parseOnReuse) {
            return null;
        }
        // Only whitespace introduced by the enclosing GSP may surround the
        // layout. Siblings, wrappers and transformed output need parsing.
        CharSequence layout = nestedLayout.renderedContent;
        int length = output.length();
        int extra = length - layout.length();
        if (extra < 0) {
            return null;
        }
        int start = skipWhitespace(output) - skipWhitespace(layout);
        if (start < 0 || start > extra) {
            return null;
        }
        if (!nestedLayout.matchesLayout(output, start)) {
            return null;
        }
        for (int i = start + layout.length(); i < length; i++) {
            if (!Character.isWhitespace(output.charAt(i))) {
                return null;
            }
        }
        nestedLayout.useRenderedProperties();
        return nestedLayout;
    }

    // A source page and chained decorators read the original values. Content that
    // was written out and is decorated again has the values a parser would find, under
    // the names it would use: exactly as written, without aliases or nesting at the dots.
    private void useRenderedProperties() {
        pageProperties.keySet().removeIf(name -> name.startsWith("meta."));
        pageProperties.putAll(renderedProperties);
        ContentProperty root = delegate.getExtractedProperties();
        if (propertiesMaterialized) {
            clearValues(root.getChild("meta"));
            for (Map.Entry<String, String> entry : renderedProperties.entrySet()) {
                setByDottedName(root, entry.getKey(), entry.getValue());
            }
        }
        renderedProperties.clear();
        for (MetaTag tag : capturedMetaTags) {
            if (tag.name() != null) {
                setMeta(root.getChild("meta"), "meta.", tag.name(), tag.content());
            } else if (tag.httpEquiv() != null) {
                setMeta(root.getChild("meta").getChild("http-equiv"), "meta.http-equiv.", tag.httpEquiv(), tag.content());
            }
        }
    }

    private void setMeta(ContentProperty parent, String prefix, String name, String content) {
        parent.getChild(name).setValue(content);
        if (content == null) {
            pageProperties.remove(prefix + name);
        } else if (name.indexOf('.') < 0) {
            // A layout that forwards this head takes its properties from here.
            pageProperties.put(prefix + name, content);
        }
    }

    private static void clearValues(ContentProperty property) {
        property.setValue(null);
        for (ContentProperty child : property.getChildren()) {
            clearValues(child);
        }
    }

    // A tag can write markup directly, bypassing the GSP capture tags, and a
    // captured tag can end up outside the output, or in it with other content than
    // was captured, when a tag around it rewrites its body. Check for these during the
    // existing output comparison, so SiteMesh can extract the actual properties
    // without parsing ordinary layouts. Markup for which SiteMesh has a rule
    // that the capture tags do not implement needs parsing as well, and so does
    // markup whose tags SiteMesh skips, such as a comment, but the capture tags do not.
    private boolean matchesLayout(CharSequence output, int start) throws IOException {
        int metas = 0;
        int titles = titleCaptured ? 1 : 0;
        int heads = headBuffer != null ? 1 : 0;
        int bodies = 1;
        int length = renderedContent.length();
        for (int i = 0; i < length; i++) {
            char c = renderedContent.charAt(i);
            if (output.charAt(start + i) != c) {
                return false;
            }
            if (c == '<' && i + 1 < length) {
                boolean uncaptured = switch (Character.toLowerCase(renderedContent.charAt(i + 1))) {
                    case 'm' -> isTag(renderedContent, i, "<meta") && !isCapturedMeta(i, metas++);
                    // The capture tags do not record attributes of these.
                    case 't' -> isTag(renderedContent, i, "<title") &&
                            (--titles < 0 || !isWritten(i, "<title>", titleContent, "</title>"));
                    case 'h' -> isTag(renderedContent, i, "<html") && !isBare(i, "<html") ||
                            isTag(renderedContent, i, "<head") &&
                                    (--heads < 0 || !isWritten(i, "<head>", headBuffer, "</head>"));
                    case 'b' -> isTag(renderedContent, i, "<body") &&
                            (--bodies < 0 || !isWritten(i, (bodyTag != null ? bodyTag : "<body") + '>', bodyBuffer, "</body>"));
                    // Captured content and parameters never emit their wrapper tags.
                    case 'c' -> isTag(renderedContent, i, "<content");
                    case 'p' -> isTag(renderedContent, i, "<parameter");
                    case 'f' -> isTag(renderedContent, i, "<frameset");
                    case 's' -> startsWithIgnoreCase(renderedContent, i, "<sitemesh:") ||
                            isTag(renderedContent, i, "<script") && hidesSection(i, "</script>");
                    case 'x' -> isTag(renderedContent, i, "<xmp") && hidesSection(i, "</xmp>") ||
                            isTag(renderedContent, i, "<xml") && hidesSection(i, "</xml>");
                    case '?' -> hidesSection(i, "?>");
                    case '!' -> startsWithIgnoreCase(renderedContent, i, "<!--") ||
                            startsWithIgnoreCase(renderedContent, i, "<![");
                    default -> false;
                };
                if (uncaptured) {
                    return false;
                }
            }
        }
        return metas == capturedMetaTags.size() && titles == 0 && heads == 0 && bodies == 0;
    }

    // Whether the output has the section exactly as it was captured.
    private boolean isWritten(int start, String openTag, CharSequence content, String closeTag) throws IOException {
        if (content == null) {
            return false;
        }
        OutputMatcher matcher = new OutputMatcher(renderedContent, start);
        matcher.write(openTag);
        if (content instanceof StreamCharBuffer buffer) {
            buffer.writeTo(matcher);
        } else {
            matcher.write(content.toString());
        }
        matcher.write(closeTag);
        return matcher.matches;
    }

    // SiteMesh reads no tags in a script, for example, but the GSP preprocessor does.
    private boolean hidesSection(int start, String end) {
        int limit = indexOfIgnoreCase(renderedContent, end, start + 1);
        if (limit < 0) {
            limit = renderedContent.length();
        }
        for (int i = indexOf(renderedContent, '<', start + 1); i >= 0 && i < limit; i = indexOf(renderedContent, '<', i + 1)) {
            int nameStart = i + 1 < limit && renderedContent.charAt(i + 1) == '/' ? i + 2 : i + 1;
            for (String name : SECTION_NAMES) {
                if (startsWithIgnoreCase(renderedContent, nameStart, name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isCapturedMeta(int start, int index) {
        if (index >= capturedMetaTags.size() || capturedMetaTags.get(index) == null) {
            return false;
        }
        String tag = capturedMetaTags.get(index).openTag();
        int end = start + tag.length();
        if (end >= renderedContent.length()) {
            return false;
        }
        for (int i = 0; i < tag.length(); i++) {
            if (renderedContent.charAt(start + i) != tag.charAt(i)) {
                return false;
            }
        }
        char boundary = renderedContent.charAt(end);
        return boundary == '>' || boundary == '/';
    }

    private boolean isBare(int start, String prefix) {
        return renderedContent.charAt(start + prefix.length()) == '>';
    }

    private static boolean isTag(CharSequence markup, int start, String prefix) {
        int end = start + prefix.length();
        return isOpenTag(markup, start, prefix) || end < markup.length() && markup.charAt(end) == '/' &&
                startsWithIgnoreCase(markup, start, prefix);
    }

    private static boolean isOpenTag(CharSequence markup, int start, String prefix) {
        int end = start + prefix.length();
        if (end >= markup.length()) {
            return false;
        }
        char boundary = markup.charAt(end);
        return (boundary == '>' || Character.isWhitespace(boundary)) && startsWithIgnoreCase(markup, start, prefix);
    }

    // The prefix is in lower case.
    private static boolean startsWithIgnoreCase(CharSequence markup, int start, String prefix) {
        if (start + prefix.length() > markup.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (Character.toLowerCase(markup.charAt(start + i)) != prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static int skipWhitespace(CharSequence text) {
        int index = 0;
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
        return index;
    }

    public void setHeadBuffer(StreamCharBuffer buffer) {
        this.headBuffer = buffer;
        markUsed();
    }

    public void setBodyBuffer(StreamCharBuffer buffer) {
        this.bodyBuffer = buffer;
        markUsed();
    }

    public void setTitleBuffer(StreamCharBuffer buffer) {
        this.titleBuffer = buffer;
    }

    // The wrapper buffer includes <title> and its attributes. Keep the
    // inner value separately so a dynamic title can stay in its GSP buffer.
    public void captureTitle(CharSequence title) {
        titleContent = title;
        titleCaptured = true;
        markUsed();
    }

    public void setPageBuffer(StreamCharBuffer buffer) {
        this.pageBuffer = buffer;
    }

    // Attaches fully-rendered content (e.g. a layout's output after
    // inline-expanded taglibs have run) as the page's data, bypassing the
    // HTML parse step that would otherwise build the data from captured
    // buffers. Held as a CharSequence so callers can pass a CharBuffer
    // straight through without allocating an intermediate String — the
    // RawDataChunk writes via Writer.write(char[], int, int) when possible.
    public void setRenderedContent(CharSequence content) {
        this.renderedContent = content;
        markUsed();
    }

    public StreamCharBuffer getHeadBuffer() {
        return headBuffer;
    }

    public StreamCharBuffer getBodyBuffer() {
        return bodyBuffer;
    }

    public StreamCharBuffer getTitleBuffer() {
        return titleBuffer;
    }

    public StreamCharBuffer getPageBuffer() {
        return pageBuffer;
    }

    public void addContentBuffer(String tag, StreamCharBuffer buffer) {
        contentBuffers.put(tag, buffer);
        markUsed();
    }

    public void addProperty(String name, String value) {
        if (name == null || value == null) {
            return;
        }
        pageProperties.put(name, value);
        renderedProperties.remove(name);
        markUsed();
    }

    // The original value can be null, for an attribute that is written as empty.
    void addProperty(String name, String value, String renderedValue) {
        addProperty(name, value);
        if (!renderedValue.equals(value)) {
            renderedProperties.put(name, renderedValue);
        }
    }

    void requireParseOnReuse() {
        parseOnReuse = true;
    }

    // The properties of an earlier body tag stay behind, even if it was never written.
    void recordBodyTag(String openTag) {
        if (bodyTag != null) {
            requireParseOnReuse();
        }
        bodyTag = openTag;
    }

    // One emitted tag can have several property aliases, none (charset),
    // or the same name as an earlier tag. All values are as the markup has them,
    // or null for an attribute that the tag does not have.
    void recordMetaTag(String openTag, String name, String httpEquiv, String content) {
        capturedMetaTags.add(new MetaTag(openTag, name, httpEquiv, content));
    }

    // Matches no output, not even one that lacks the tag.
    void recordUnreadableMetaTag() {
        capturedMetaTags.add(null);
    }

    // A parsed source has no record of which properties its head contributed: they can
    // also come from its body or from applyLayout params. Reuse then finds the forwarded
    // tags unrecorded and leaves them to the parser.
    public void copyHeadMetadata(Content source) {
        if (source instanceof Sitemesh3CapturedPage captured) {
            capturedMetaTags.addAll(captured.capturedMetaTags);
            // Only forward captured tags, not overrides supplied through applyLayout params.
            for (Map.Entry<String, String> entry : captured.pageProperties.entrySet()) {
                if (entry.getKey().startsWith("meta.")) {
                    addProperty(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    public boolean isUsed() {
        return used;
    }

    public void markUsed() {
        this.used = true;
    }

    public boolean isTitleCaptured() {
        return titleCaptured;
    }

    public void setTitleCaptured(boolean titleCaptured) {
        this.titleCaptured = titleCaptured;
    }

    /**
     * Writes the full original page (unmerged) to the given appendable.
     * Used when decoration is skipped and the caller needs to fall back to
     * the raw response.
     */
    public void writeOriginal(Appendable out) throws IOException {
        if (pageBuffer != null) {
            pageBuffer.writeTo(appendableToWriter(out));
        }
    }

    @Override
    public ContentChunk getData() {
        materializeProperties();
        if (renderedContent != null) {
            return new RawDataChunk(renderedContent, this);
        }
        return delegate.getData();
    }

    @Override
    public ContentProperty getExtractedProperties() {
        materializeProperties();
        return delegate.getExtractedProperties();
    }

    @Override
    public CharSequenceBuffer createDataOnlyBuffer() {
        return delegate.createDataOnlyBuffer();
    }

    private void materializeProperties() {
        if (propertiesMaterialized) {
            return;
        }
        // Double-checked locking: two async-dispatch threads could both see
        // propertiesMaterialized == false before either sets it. Without the
        // synchronized block, both would walk and mutate the InMemoryContent
        // delegate concurrently, leaving it in a partially-initialized state.
        synchronized (this) {
            if (propertiesMaterialized) {
                return;
            }
            propertiesMaterialized = true;
            doMaterializeProperties();
        }
    }

    private void doMaterializeProperties() {
        ContentProperty root = delegate.getExtractedProperties();

        // pageBuffer is only set for fallback paths where the full rendered
        // output is wrapped; renderedContent is the hot path (handled by
        // getData() returning a RawDataChunk directly, no setValue needed).
        if (pageBuffer != null) {
            delegate.getData().setValue(pageBuffer);
        }

        if (headBuffer != null) {
            root.getChild("head").setValue(extractHead());
        }
        if (bodyBuffer != null) {
            root.getChild("body").setValue(bodyBuffer);
        }
        if (titleContent != null) {
            root.getChild("title").setValue(titleContent);
        } else if (titleBuffer != null) {
            root.getChild("title").setValue(titleBuffer);
        }

        for (Map.Entry<String, StreamCharBuffer> entry : contentBuffers.entrySet()) {
            root.getChild("page").getChild(entry.getKey()).setValue(entry.getValue());
        }

        for (Map.Entry<String, String> entry : pageProperties.entrySet()) {
            setByDottedName(root, entry.getKey(), entry.getValue());
        }
    }

    // Returns the head section without the <title>...</title> block when
    // the title was separately captured. Scans the buffer as a CharSequence
    // rather than materializing it to a String and running a regex —
    // saves ~head-size bytes of allocation per decorated request, and
    // avoids regex compilation on the hot path.
    private CharSequence extractHead() {
        CharSequence head = headBuffer;
        if (!titleCaptured) {
            return head;
        }
        int titleStart = indexOfTitleOpenTag(head);
        if (titleStart < 0) {
            return head;
        }
        int openTagEnd = indexOf(head, '>', titleStart + 6);
        if (openTagEnd < 0) {
            return head;
        }
        int closeStart = indexOfIgnoreCase(head, "</title>", openTagEnd + 1);
        if (closeStart < 0) {
            return head;
        }
        int closeEnd = closeStart + 8;
        int len = head.length();
        StringBuilder sb = new StringBuilder(len - (closeEnd - titleStart));
        sb.append(head, 0, titleStart);
        sb.append(head, closeEnd, len);
        return sb;
    }

    private static int indexOfTitleOpenTag(CharSequence head) {
        for (int i = indexOf(head, '<', 0); i >= 0; i = indexOf(head, '<', i + 1)) {
            if (isOpenTag(head, i, "<title")) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfIgnoreCase(CharSequence seq, String needle, int fromIndex) {
        int needleLen = needle.length();
        int max = seq.length() - needleLen;
        outer:
        for (int i = fromIndex; i <= max; i++) {
            for (int j = 0; j < needleLen; j++) {
                char c = seq.charAt(i + j);
                char n = needle.charAt(j);
                if (Character.toLowerCase(c) != Character.toLowerCase(n)) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static int indexOf(CharSequence seq, char target, int fromIndex) {
        int len = seq.length();
        for (int i = fromIndex; i < len; i++) {
            if (seq.charAt(i) == target) {
                return i;
            }
        }
        return -1;
    }

    private void setByDottedName(ContentProperty root, String dottedName, String value) {
        String[] parts = dottedName.split("\\.");
        ContentProperty current = root;
        for (String part : parts) {
            current = current.getChild(part);
        }
        current.setValue(value);
    }

    // ContentChunk whose writeValueTo emits the raw rendered content verbatim
    // instead of re-walking the property tree (which is InMemoryContent's
    // default behavior). Used when the captured page carries pre-rendered
    // layout output that has already had its placeholders inlined.
    //
    // Holds the value as CharSequence so no String copy is made at
    // construction time. writeValueTo takes a fast path through
    // Writer.write(char[], int, int) when the sequence is a CharBuffer with
    // an accessible backing array — the common case, since we receive
    // CharBuffers out of BaseSiteMeshContext's CharArrayWriter. Falls back
    // to Appendable.append for any other CharSequence shape.
    private static final class RawDataChunk implements ContentChunk {
        private CharSequence value;
        private final Content owner;

        RawDataChunk(CharSequence value, Content owner) {
            this.value = value;
            this.owner = owner;
        }

        @Override
        public boolean hasValue() {
            return value != null;
        }

        @Override
        public String getValue() {
            return value == null ? null : value.toString();
        }

        @Override
        public String getNonNullValue() {
            return value == null ? "" : value.toString();
        }

        @Override
        public void writeValueTo(Appendable out) throws IOException {
            if (value == null) {
                return;
            }
            if (out instanceof Writer && value instanceof CharBuffer) {
                CharBuffer cb = (CharBuffer) value;
                if (cb.hasArray()) {
                    ((Writer) out).write(cb.array(),
                            cb.arrayOffset() + cb.position(),
                            cb.remaining());
                    return;
                }
            }
            out.append(value);
        }

        @Override
        public void setValue(CharSequence newValue) {
            this.value = newValue;
        }

        @Override
        public Content getOwningContent() {
            return owner;
        }
    }

    private static java.io.Writer appendableToWriter(Appendable out) {
        if (out instanceof java.io.Writer) {
            return (java.io.Writer) out;
        }
        return new java.io.Writer() {
            @Override
            public void write(char[] cbuf, int off, int len) throws IOException {
                out.append(java.nio.CharBuffer.wrap(cbuf, off, len));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
    }

    private record MetaTag(String openTag, String name, String httpEquiv, String content) {
    }

    /** Compares what is written to it with the output, without collecting it first. */
    private static final class OutputMatcher extends Writer {

        private final CharSequence output;
        private int position;
        private boolean matches = true;

        private OutputMatcher(CharSequence output, int position) {
            this.output = output;
            this.position = position;
        }

        @Override
        public void write(int c) {
            matches = matches && position < output.length() && output.charAt(position++) == (char) c;
        }

        @Override
        public void write(char[] chars, int offset, int length) {
            for (int i = offset; matches && i < offset + length; i++) {
                write(chars[i]);
            }
        }

        @Override
        public void write(String text, int offset, int length) {
            for (int i = offset; matches && i < offset + length; i++) {
                write(text.charAt(i));
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }
}
