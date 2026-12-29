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
package grails.artefact

import groovy.transform.CompileStatic
import org.codehaus.groovy.runtime.InvokerHelper

import jakarta.annotation.PostConstruct

import org.springframework.web.context.request.RequestAttributes

import grails.artefact.gsp.TagLibraryInvoker
import grails.web.api.ServletAttributes
import grails.web.api.WebAttributes
import org.grails.buffer.GrailsPrintWriter
import org.grails.encoder.Encoder
import org.grails.taglib.GrailsTagException
import org.grails.taglib.GroovyPageAttributes
import org.grails.taglib.TagLibraryLookup
import org.grails.taglib.TagMethodContext
import org.grails.taglib.TagMethodInvoker
import org.grails.taglib.TagOutput
import org.grails.taglib.TemplateVariableBinding
import org.grails.taglib.encoder.OutputContextLookupHelper
import org.grails.taglib.encoder.OutputEncodingStack
import org.grails.taglib.encoder.WithCodecHelper
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.taglib.TagLibraryPropertyAccess
import org.grails.web.taglib.WebRequestTemplateVariableBinding
import org.grails.web.util.GrailsApplicationAttributes

/**
 * A trait that makes a class into a GSP tag library
 *
 * @since 3.0
 * @author Jeff Brown
 * @author Graeme Rocher
 */
@CompileStatic
trait TagLibrary implements WebAttributes, ServletAttributes, TagLibraryInvoker {

    private Encoder rawEncoder

    /**
     * Retained deliberately, and deliberately empty.
     *
     * <p>Every tag in every namespace used to be installed onto this tag library's metaclass here, so
     * that a tag library calling another tag found a method rather than falling through to
     * methodMissing. Tags are resolved through the tag library lookup instead, so there is nothing to
     * install and nothing to initialise.
     *
     * <p>It cannot simply be deleted. A trait method is part of the binary contract: Groovy weaves a
     * call to the generated helper into every implementing class, so a tag library from a plugin
     * compiled against an earlier release calls this method by name at construction. Removing it
     * raises NoSuchMethodError for every such tag library - which is what happened when it was.
     */
    @PostConstruct
    void initializeTagLibrary() {
    }

    Object raw(Object value) {
        Encoder encoder = WithCodecHelper.lookupEncoder(getGrailsApplication(), 'Raw')
        if (encoder == null) {
            return InvokerHelper.invokeMethod(value, 'encodeAsRaw', null)
        }
        return encoder.encode(value)
    }

    /**
     * Throws a GrailsTagException
     *
     * @param message The error message
     */
    void throwTagError(String message) {
        throw new GrailsTagException(message)
    }

    String getTaglibNamespace() {
        MetaClass metaClass = InvokerHelper.getMetaClass((Object) this)
        MetaProperty namespaceProperty = metaClass.hasProperty(this, 'namespace')
        if (namespaceProperty == null) {
            return TagOutput.DEFAULT_NAMESPACE
        }
        // Read on every unqualified tag call. GroovyObject.getProperty allocates on each read, so a
        // getter is invoked through the property that was just looked up instead, unless the tag
        // library replaces property access.
        if (namespaceProperty instanceof MetaBeanProperty && ((MetaBeanProperty) namespaceProperty).getter != null &&
                !TagLibraryPropertyAccess.isCustomized((GroovyObject) this, metaClass)) {
            return namespaceProperty.getProperty(this)
        }
        return ((GroovyObject) this).getProperty('namespace')
    }

    /**
     * Obtains the page scope instance
     *
     * @return  The page scope instance
     */
    TemplateVariableBinding getPageScope() {
        GrailsWebRequest webRequest = getWebRequest()
        TemplateVariableBinding binding = (TemplateVariableBinding) webRequest.getAttribute(GrailsApplicationAttributes.PAGE_SCOPE, RequestAttributes.SCOPE_REQUEST)
        if (binding == null) {
            binding = new TemplateVariableBinding(new WebRequestTemplateVariableBinding(webRequest))
            binding.root = true
            webRequest.setAttribute(GrailsApplicationAttributes.PAGE_SCOPE, binding, RequestAttributes.SCOPE_REQUEST)
        }
        binding
    }

    /**
     * Obtains the currently output writer

     * @return The writer to use
     */
    GrailsPrintWriter getOut() {
        OutputEncodingStack.currentStack().taglibWriter
    }

    /**
     * Sets the current output writer
     * @param newOut The new output writer
     */
    void setOut(Writer newOut) {
        OutputEncodingStack.currentStack().push(newOut, true)
    }

    /**
     * Property missing implementation that looks up tag library namespaces or tags in the default namespace
     *
     * @param name The property name
     * @return A tag namespace or a tag in the default namespace
     *
     * @throws MissingPropertyException When no tag namespace or tag is found
     */
    Object propertyMissing(String name) {
        if (name == 'attrs') {
            def contextAttrs = TagMethodContext.currentAttrs()
            if (contextAttrs != null) {
                return contextAttrs
            }
        }
        if (name == 'body') {
            def contextBody = TagMethodContext.currentBody()
            if (contextBody != null) {
                return contextBody
            }
        }
        TagLibraryLookup gspTagLibraryLookup = getTagLibraryLookup()
        if (gspTagLibraryLookup != null) {

            Object result = gspTagLibraryLookup.lookupNamespaceDispatcher(name)
            if (result == null) {
                String resolvedNamespace = getTaglibNamespace()
                GroovyObject tagLibrary = gspTagLibraryLookup.lookupTagLibrary(resolvedNamespace, name)
                if (tagLibrary == null) {
                    resolvedNamespace = TagOutput.DEFAULT_NAMESPACE
                    tagLibrary = gspTagLibraryLookup.lookupTagLibrary(TagOutput.DEFAULT_NAMESPACE, name)
                }

                if (tagLibrary != null) {
                    Object tagProperty = TagMethodInvoker.getClosureTagProperty(tagLibrary, name)
                    if (tagProperty instanceof Closure) {
                        result = ((Closure<?>) tagProperty).clone()
                    } else if (TagMethodInvoker.hasInvokableTagMethod(tagLibrary, name)) {
                        final String currentNamespace = resolvedNamespace
                        result = { Map attrs = [:], Closure body = null ->
                            Object output = TagOutput.captureTagOutput(gspTagLibraryLookup, currentNamespace, name, attrs, body, OutputContextLookupHelper.lookupOutputContext())
                            boolean gspTagSyntaxCall = attrs instanceof GroovyPageAttributes && ((GroovyPageAttributes) attrs).gspTagSyntaxCall()
                            boolean returnsObject = gspTagLibraryLookup.doesTagReturnObject(currentNamespace, name)
                            if (gspTagSyntaxCall && !returnsObject && output != null) {
                                OutputEncodingStack.currentStack().taglibWriter.print(output)
                                return null
                            }
                            output
                        }
                    }
                }
            }
            if (result != null) {
                return result
            }
        }

        throw new MissingPropertyException(name, this.getClass())
    }

}
