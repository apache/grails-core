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
package org.grails.web.taglib.jsp;

import java.beans.PropertyDescriptor;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import groovy.lang.Closure;

import jakarta.servlet.jsp.JspException;
import jakarta.servlet.jsp.JspTagException;
import jakarta.servlet.jsp.tagext.BodyContent;
import jakarta.servlet.jsp.tagext.BodyTagSupport;
import jakarta.servlet.jsp.tagext.DynamicAttributes;

import org.springframework.beans.BeanWrapper;
import org.springframework.beans.BeanWrapperImpl;

import grails.util.Holders;
import org.grails.buffer.FastStringPrintWriter;
import org.grails.encoder.Encodeable;
import org.grails.encoder.Encoder;
import org.grails.taglib.TagLibraryLookup;
import org.grails.taglib.TagOutput;
import org.grails.taglib.encoder.OutputContext;
import org.grails.taglib.encoder.OutputContextLookupHelper;
import org.grails.taglib.encoder.OutputEncodingStack;

/**
 * A tag that invokes a tag defined in a the Grails dynamic tag library. Authors of Grails tags
 * who want their tags to work in JSP should sub-class this class and call "setTagName" to set
 * the tagName of the tag within the Grails taglib
 *
 * @author Graeme Rocher
 * @since 16-Jan-2006
 * @deprecated
 */
@Deprecated
public class JspInvokeGrailsTagLibTag extends BodyTagSupport implements DynamicAttributes {
    private static final long serialVersionUID = 4688821761801666631L;
    private static final String ZERO_ARGUMENTS = "zeroArgumentsFlag";
    private static final String GROOVY_DEFAULT_ARGUMENT = "it";
    private static final String NAME_ATTRIBUTE = "tagName";
    private static final Pattern ATTRIBUTE_MAP = Pattern.compile("(\\s*(\\S+)\\s*:\\s*(\\S+?)(,|$){1}){1}");

    private String tagName;
    private int invocationCount;
    private List<Object> invocationArgs = new ArrayList<>();
    private List<String> invocationBodyContent = new ArrayList<>();
    private BeanWrapper bean;
    protected Map<String, Object> attributes = new HashMap<>();
    private FastStringPrintWriter sw;
    private PrintWriter out;
    private final String markerPrefix = "jspBody" + UUID.randomUUID().toString().replace("-", "") + "n";
    private final List<BodyMarker> bodyMarkers = new ArrayList<>();

    public JspInvokeGrailsTagLibTag() {
        bean = new BeanWrapperImpl(this);
    }

    @Override
    public final int doStartTag() throws JspException {
        for (PropertyDescriptor pd : bean.getPropertyDescriptors()) {
            if (pd.getPropertyType() == String.class &&
                    !pd.getName().equals(NAME_ATTRIBUTE) &&
                    bean.isWritableProperty(pd.getName()) &&
                    bean.isReadableProperty(pd.getName())) {

                String propertyValue = (String) bean.getPropertyValue(pd.getName());

                if (propertyValue != null) {
                    String trimmed = propertyValue.trim();
                    if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                        trimmed = trimmed.substring(1, trimmed.length() - 1);
                        Matcher m = ATTRIBUTE_MAP.matcher(trimmed);
                        Map<String, Object> attributeMap = new HashMap<>();
                        while (m.find()) {
                            String attributeName = m.group(1);
                            String attributeValue = m.group(2);
                            attributeMap.put(attributeName, attributeValue);
                        }
                        attributes.put(pd.getName(), attributeMap);
                    }
                    else {
                        attributes.put(pd.getName(), propertyValue);
                    }
                }
            }
        }
        return doStartTagInternal();
    }

    protected int doStartTagInternal() {
        // a JSP container can use one handler for several tags without calling release(), also after a use that failed
        invocationCount = 0;
        invocationArgs.clear();
        invocationBodyContent.clear();
        bodyMarkers.clear();

        sw = FastStringPrintWriter.newInstance();
        out = sw;
        OutputContext outputContext = OutputContextLookupHelper.lookupOutputContext();
        Writer enclosingWriter = outputContext.getCurrentWriter();
        try {
            out.print(TagOutput.captureTagOutput(getTagLibraryLookup(), TagOutput.DEFAULT_NAMESPACE, getTagName(),
                    attributes, createBody(outputContext), outputContext));
        }
        finally {
            // the capture leaves its own writer behind, and pageContext.getOut() may read the current writer
            outputContext.setCurrentWriter(enclosingWriter);
        }

        if (invocationCount == 0) {
            return SKIP_BODY;
        }
        Collections.reverse(invocationArgs);
        setCurrentArgument();
        return EVAL_BODY_BUFFERED;
    }

    private TagLibraryLookup getTagLibraryLookup() {
        return Holders.getGrailsApplication().getMainContext().getBean("gspTagLibraryLookup", TagLibraryLookup.class);
    }

    /**
     * Creates a body that returns a marker, which {@link #insertBodies(String)} replaces with the content of the JSP
     * body.
     */
    private Closure<?> createBody(OutputContext outputContext) {
        return new Closure<Object>(this) {
            private static final long serialVersionUID = 1861498565854341886L;

            @SuppressWarnings("unused")
            public Object doCall(Object[] args) {
                return call(args);
            }

            @Override
            public Object call(Object... args) {
                invocationArgs.add(args.length > 0 ? args[0] : ZERO_ARGUMENTS);
                OutputEncodingStack stack = OutputEncodingStack.currentStack(outputContext);
                Encoder outputEncoder = stack.getTaglibEncoder() != null ? stack.getTaglibEncoder() : stack.getDefaultTaglibEncoder();
                return new BodyMarker(invocationCount++, Collections.emptyList(), outputEncoder);
            }
        };
    }

    /**
     * Replaces each marker with the content of its JSP body. A body that JSP did not evaluate is empty.
     */
    private String insertBodies(String content) {
        return Pattern.compile(markerPrefix + "(\\d+)x").matcher(content).replaceAll(match -> {
            BodyMarker marker = bodyMarkers.get(Integer.parseInt(match.group(1)));
            String body = marker.invocation < invocationBodyContent.size() ? invocationBodyContent.get(marker.invocation) : "";
            return Matcher.quoteReplacement(marker.encodeBody(body));
        });
    }

    /**
     * Stands for the content of a JSP body, which is evaluated after the tag has run. It records the encoders that the
     * tag applies to it, so that the content gets the same ones. It has only letters and digits, which codecs that
     * escape characters leave as they are.
     */
    private final class BodyMarker implements CharSequence, Encodeable {
        private final int invocation;
        private final List<Encoder> encoders;
        private final Encoder outputEncoder;
        private final String text;

        BodyMarker(int invocation, List<Encoder> encoders, Encoder outputEncoder) {
            this.invocation = invocation;
            this.encoders = encoders;
            this.outputEncoder = outputEncoder;
            this.text = markerPrefix + bodyMarkers.size() + "x";
            bodyMarkers.add(this);
        }

        @Override
        public CharSequence encode(Encoder encoder) {
            List<Encoder> applied = new ArrayList<>(encoders);
            applied.add(encoder);
            return new BodyMarker(invocation, applied, outputEncoder);
        }

        private String encodeBody(String body) {
            Object encoded = body;
            for (Encoder encoder : encoders) {
                encoded = encoder.encode(encoded);
            }
            return String.valueOf(outputEncoder != null ? outputEncoder.encode(encoded) : encoded);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(int index) {
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return text.subSequence(start, end);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private void setCurrentArgument() {
        if (invocationCount == 0) {
            return;
        }

        Object arg = invocationArgs.get(invocationCount - 1);
        if (arg.equals(ZERO_ARGUMENTS)) {
            pageContext.setAttribute(GROOVY_DEFAULT_ARGUMENT, null);
        }
        else {
            pageContext.setAttribute(GROOVY_DEFAULT_ARGUMENT, arg);
        }
    }

    @Override
    public int doAfterBody() throws JspException {

        BodyContent b = getBodyContent();
        if (invocationCount > 0) {
            if (b != null) {
                invocationBodyContent.add(b.getString());
                b.clearBody();
            }
        }

        invocationCount--;
        setCurrentArgument();
        if (invocationCount < 1) {
            return SKIP_BODY;
        }

        return EVAL_BODY_BUFFERED;
    }

    @Override
    public int doEndTag() throws JspException {
        String tagContent = insertBodies(sw.toString());
        try {
            pageContext.getOut().write(tagContent);
            out.close();
        }
        catch (IOException e) {
            throw new JspTagException("I/O error writing tag contents [" + tagContent + "] to response out");
        }
        return SKIP_BODY;
    }

    public String getTagName() {
        return tagName;
    }

    public void setTagName(String tagName) {
        this.tagName = tagName;
    }

    public final void setDynamicAttribute(String uri, String localName, Object value) throws JspException {
        if (value instanceof String) {
            String stringValue = (String) value;
            String trimmed = stringValue.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                trimmed = trimmed.substring(1, trimmed.length() - 1);
                Matcher m = ATTRIBUTE_MAP.matcher(trimmed);
                Map<String, Object> attributeMap = new HashMap<>();
                while (m.find()) {
                    String attributeName = m.group(1);
                    String attributeValue = m.group(2);
                    attributeMap.put(attributeName, attributeValue);
                }
                attributes.put(localName, attributeMap);
            }
            else {
                attributes.put(localName, value);
            }
        }
        else {
            attributes.put(localName, value);
        }
    }
}
