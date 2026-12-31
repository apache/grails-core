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
package org.grails.web.servlet.mvc;

import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.PropertyEditorRegistry;
import org.springframework.beans.PropertyEditorRegistrySupport;
import org.springframework.context.ApplicationContext;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.handler.DispatcherServletWebRequest;
import org.springframework.web.servlet.support.RequestContextUtils;
import org.springframework.web.util.UrlPathHelper;

import grails.core.GrailsApplication;
import grails.core.GrailsControllerClass;
import grails.util.Holders;
import grails.validation.DeferredBindingActions;
import grails.web.mvc.FlashScope;
import grails.web.servlet.mvc.GrailsHttpSession;
import grails.web.servlet.mvc.GrailsParameterMap;
import org.grails.core.artefact.ControllerArtefactHandler;
import org.grails.core.io.support.GrailsFactoriesLoader;
import org.grails.encoder.CodecLookupHelper;
import org.grails.encoder.DefaultEncodingStateRegistry;
import org.grails.encoder.Encoder;
import org.grails.encoder.EncodingStateRegistry;
import org.grails.encoder.EncodingStateRegistryLookup;
import org.grails.encoder.EncodingStateRegistryLookupHolder;
import org.grails.web.beans.PropertyEditorRegistryUtils;
import org.grails.web.pages.FilteringCodecsByContentTypeSettings;
import org.grails.web.servlet.mvc.exceptions.ControllerExecutionException;
import org.grails.web.util.GrailsApplicationAttributes;
import org.grails.web.util.WebUtils;

/**
 * Encapsulates a Grails request. An instance of this class is bound to the current thread using
 * Spring's RequestContextHolder which can later be retrieved using:
 *
 * def webRequest = RequestContextHolder.currentRequestAttributes()
 *
 * <p>The request this exposes through {@link #getRequest()} is always the outermost request, so wrappers
 * contributed by other filters keep working. Multipart capabilities are discovered from its wrapper chain
 * rather than by substituting the request - see
 * {@link org.grails.web.util.WebUtils#resolveMultipartRequest(HttpServletRequest)}.
 *
 * @author Graeme Rocher
 * @since 3.0
 */
public class GrailsWebRequest extends DispatcherServletWebRequest {

    private static final String REDIRECT_CALLED = GrailsApplicationAttributes.REDIRECT_ISSUED;

    /** Servlet context attribute caching the {@link GrailsApplicationAttributes} for that context. */
    private static final String GRAILS_APPLICATION_ATTRIBUTES = GrailsWebRequest.class.getName() + ".ATTRIBUTES";

    private static final Class<? extends GrailsApplicationAttributes> grailsApplicationAttributesClass = GrailsFactoriesLoader.loadFactoryClasses(GrailsApplicationAttributes.class, GrailsWebRequest.class.getClassLoader()).get(0);
    private static final Constructor<? extends GrailsApplicationAttributes> grailsApplicationAttributesConstructor = ClassUtils.getConstructorIfAvailable(grailsApplicationAttributesClass, ServletContext.class);
    private GrailsApplicationAttributes attributes;
    private GrailsParameterMap params;
    private GrailsParameterMap originalParams;
    private GrailsHttpSession session;
    private boolean renderView = true;
    private boolean skipFilteringCodec = false;
    private Encoder filteringEncoder;
    public static final String ID_PARAMETER = "id";
    private final List<ParameterCreationListener> parameterCreationListeners = new ArrayList<>();
    private final UrlPathHelper urlHelper = UrlPathHelper.defaultInstance;
    private ApplicationContext applicationContext;
    private String baseUrl;
    private HttpServletResponse wrappedResponse;

    private EncodingStateRegistry encodingStateRegistry;

    public GrailsWebRequest(HttpServletRequest request, HttpServletResponse response, GrailsApplicationAttributes attributes) {
        super(request, response);
        this.attributes = attributes;
        this.applicationContext = attributes.getApplicationContext();
        inheritEncodingStateRegistry();
    }

    public GrailsWebRequest(HttpServletRequest request, HttpServletResponse response, ServletContext servletContext) {
        super(request, response);
        attributes = resolveAttributes(servletContext);
        this.applicationContext = attributes.getApplicationContext();
        inheritEncodingStateRegistry();
    }

    /**
     * Returns the {@link GrailsApplicationAttributes} for the given servlet context, creating it on first
     * use and caching it in the servlet context afterwards.
     * <p>
     * The attributes object holds no request state - it caches the beans it describes as "used very often" -
     * so building one per request both paid for a reflective construction and discarded those caches every
     * request. It is rebuilt if the {@code ApplicationContext} it was resolved against is no longer current,
     * which keeps a restarted or re-created context (as happens between tests) from being served a stale one.
     */
    private static GrailsApplicationAttributes resolveAttributes(ServletContext servletContext) {
        if (servletContext == null) {
            return createAttributes(null);
        }
        Object cached = servletContext.getAttribute(GRAILS_APPLICATION_ATTRIBUTES);
        if (cached instanceof GrailsApplicationAttributes grailsApplicationAttributes &&
                grailsApplicationAttributes.getApplicationContext() == currentApplicationContext(servletContext)) {
            return grailsApplicationAttributes;
        }
        GrailsApplicationAttributes attributes = createAttributes(servletContext);
        servletContext.setAttribute(GRAILS_APPLICATION_ATTRIBUTES, attributes);
        return attributes;
    }

    private static ApplicationContext currentApplicationContext(ServletContext servletContext) {
        Object applicationContext = servletContext.getAttribute(GrailsApplicationAttributes.APPLICATION_CONTEXT);
        if (applicationContext instanceof ApplicationContext context) {
            return context;
        }
        return Holders.findApplicationContext();
    }

    private static GrailsApplicationAttributes createAttributes(ServletContext servletContext) {
        try {
            return grailsApplicationAttributesConstructor.newInstance(servletContext);
        }
        catch (Exception e) {
            ReflectionUtils.rethrowRuntimeException(e);
            return null;
        }
    }

    public GrailsWebRequest(HttpServletRequest request, HttpServletResponse response, ServletContext servletContext, ApplicationContext applicationContext) {
        this(request, response, servletContext);
        this.applicationContext = applicationContext;
    }

    /**
     * Discards the cached params so they are rebuilt and pick up uploaded files, for when multipart
     * resolution happens after params were already read.
     * See <a href="https://github.com/apache/grails-core/issues/13837">gh-13837</a>.
     *
     * @since 8.0
     */
    public void multipartRequestResolved() {
        this.originalParams = null;
        this.params = null;
    }

    /**
     * @param multipartRequest the resolved multipart request
     *
     * @deprecated as of 8.0, use {@link #multipartRequestResolved()} instead. Grails no longer holds the
     *             resolved multipart request in place of the request it was bound to; the resolver publishes
     *             it as {@link org.grails.web.util.WebUtils#MULTIPART_HTTP_SERVLET_REQUEST_ATTRIBUTE} and it
     *             is found from there or by unwrapping. This publishes the argument on the current request
     *             and discards the cached params, so an existing caller keeps working.
     */
    @Deprecated(since = "8.0")
    public void setMultipartRequest(HttpServletRequest multipartRequest) {
        if (multipartRequest != null) {
            getRequest().setAttribute(WebUtils.MULTIPART_HTTP_SERVLET_REQUEST_ATTRIBUTE, multipartRequest);
        }
        multipartRequestResolved();
    }

    private void inheritEncodingStateRegistry() {
        GrailsWebRequest parentRequest = GrailsWebRequest.lookup(getRequest());
        if (parentRequest != null) {
            this.encodingStateRegistry = parentRequest.getEncodingStateRegistry();
        }
    }

    /**
     * Overriden to return the GrailsParameterMap instance,
     *
     * @return An instance of GrailsParameterMap
     */
    @Override
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public Map getParameterMap() {
        if (params == null) {
            resetParams();
        }
        return params;
    }

    @Override
    public void requestCompleted() {
        super.requestCompleted();
        DeferredBindingActions.clear();
    }

    /**
     * @return the out
     */
    public Writer getOut() {
        Writer out = attributes.getOut(getRequest());
        if (out == null) {
            try {
                return getCurrentResponse().getWriter();
            } catch (IOException e) {
                throw new ControllerExecutionException("Error retrieving response writer: " + e.getMessage(), e);
            }
        }
        return out;
    }

    /**
     * Whether the web request is still active
     * @return true if it is
     */
    public boolean isActive() {
        return super.isRequestActive();
    }

    /**
     * @param out the out to set
     */
    public void setOut(Writer out) {
        attributes.setOut(getRequest(), out);
    }

    /**
     * @return The ServletContext instance
     */
    public ServletContext getServletContext() {
        return attributes.getServletContext();
    }

    /**
     * Returns the context path of the request.
     * @return the path
     */
    @Override
    public String getContextPath() {
        final HttpServletRequest request = getRequest();
        String appUri = (String) request.getAttribute(GrailsApplicationAttributes.APP_URI_ATTRIBUTE);
        if (appUri == null) {
            appUri = urlHelper.getContextPath(request);
        }
        return appUri;
    }

    /**
     * @return The FlashScope instance for the current request
     */
    public FlashScope getFlashScope() {
        return attributes.getFlashScope(getRequest());
    }

    /**
     * @return The currently executing request
     *
     * <p>This used to return the resolved multipart request in place of the request Grails was bound to.
     * That substitution is gone, so this and {@link #getRequest()} are the same object; either may be
     * called.</p>
     */
    public HttpServletRequest getCurrentRequest() {
        return getRequest();
    }

    public HttpServletResponse getCurrentResponse() {
        if (wrappedResponse != null) {
            return wrappedResponse;
        } else {
            return getResponse();
        }
    }

    public HttpServletResponse getWrappedResponse() {
        return wrappedResponse;
    }

    public void setWrappedResponse(HttpServletResponse wrappedResponse) {
        this.wrappedResponse = wrappedResponse;
    }

    /**
     * @return The Grails params object
     */
    public GrailsParameterMap getParams() {
        if (params == null) {
            resetParams();
        }
        return params;
    }

    /**
     * @return The Grails params object
     */
    public GrailsParameterMap getOriginalParams() {
        if (originalParams == null) {
            originalParams = new GrailsParameterMap(getRequest());
        }
        return originalParams;
    }

    /**
     * Whether {@link #getParams()} has a value for the given name, without creating the params where nothing has read
     * them yet. In that case the names they would be created from are consulted, which are those of the parameters of
     * the request and of the text fields and uploaded files of its resolved multipart request. The answer is the same
     * either way, so a parameter such as {@code format.name} also gives {@code format} a value, the nested params.
     *
     * @param name The name of the parameter
     * @return true if there is a value, which may be empty
     * @since 10.0
     */
    public boolean hasParameter(String name) {
        if (params != null) {
            return params.get(name) != null;
        }
        if (originalParams != null) {
            return originalParams.get(name) != null;
        }
        HttpServletRequest request = getRequest();
        Map<String, ?> parameters = WebUtils.readParameterMap(request);
        if (isValue(parameters.get(name))) {
            return true;
        }
        MultipartHttpServletRequest multipartRequest = WebUtils.resolveMultipartRequest(request);
        if (multipartRequest == null) {
            return hasNestedValue(parameters.keySet(), name);
        }
        // Merged as GrailsParameterMap does: a file displaces a parameter, but a text field does not displace a
        // parameter of the request, not even one with a null value
        Map<String, ?> textFields = multipartRequest == request ? parameters : WebUtils.readParameterMap(multipartRequest);
        Map<String, ?> files = multipartRequest.getMultiFileMap();
        if (files.get(name) != null || (parameters.get(name) == null && isValue(textFields.get(name)))) {
            return true;
        }
        Set<String> names = new LinkedHashSet<>(parameters.keySet());
        names.addAll(textFields.keySet());
        names.addAll(files.keySet());
        return hasNestedValue(names, name);
    }

    /**
     * Whether a {@link GrailsParameterMap} has a value for a parameter with the given one, which it unwraps from an
     * array of one element.
     */
    private static boolean isValue(Object value) {
        return value instanceof String[] strings && strings.length == 1 ? strings[0] != null : value != null;
    }

    /**
     * Whether a {@link GrailsParameterMap} created from parameters with the given names, in that order, would have
     * nested params for the name, which has no value of its own. They are created for the part of a parameter name
     * before its first dot, less one leading underscore, and are lost to a later parameter of exactly that name, as its
     * null value replaces them.
     */
    private static boolean hasNestedValue(Set<String> parameterNames, String name) {
        boolean nested = false;
        for (String parameterName : parameterNames) {
            if (parameterName.equals(name)) {
                nested = false;
            }
            else if (!nested) {
                int dot = parameterName.indexOf('.');
                if (dot != -1) {
                    int start = parameterName.charAt(0) == '_' ? 1 : 0;
                    nested = dot - start == name.length() && parameterName.startsWith(name, start);
                }
            }
        }
        return nested;
    }

    /**
     * Reset params by re-reading and initializing parameters from request
     */
    public void resetParams() {
        params = (GrailsParameterMap) getOriginalParams().clone();
    }

    @SuppressWarnings("rawtypes")
    public void addParametersFrom(Map previousParams) {
        if (previousParams instanceof GrailsParameterMap) {
            getParams().addParametersFrom((GrailsParameterMap) previousParams);
        } else {
            for (Object key : previousParams.keySet()) {
                String name = String.valueOf(key);
                getParams().put(name, previousParams.get(key));
            }
        }
    }

    /**
     * Informs any parameter creation listeners.
     */
    public void informParameterCreationListeners() {
        for (ParameterCreationListener parameterCreationListener : parameterCreationListeners) {
            parameterCreationListener.paramsCreated(getParams());
        }
    }

    /**
     * @return The Grails session object
     */
    public GrailsHttpSession getSession() {
        if (session == null) {
            session = new GrailsHttpSession(getRequest());
        }

        return session;
    }

    /**
     * @return The GrailsApplicationAttributes instance
     */
    public GrailsApplicationAttributes getAttributes() {
        return attributes;
    }

    public void setActionName(String actionName) {
        getRequest().setAttribute(GrailsApplicationAttributes.ACTION_NAME_ATTRIBUTE, actionName);
    }

    public void setControllerName(String controllerName) {
        getRequest().setAttribute(GrailsApplicationAttributes.CONTROLLER_NAME_ATTRIBUTE, controllerName);
    }

    public void setControllerNamespace(String controllerNamespace) {
        getRequest().setAttribute(GrailsApplicationAttributes.CONTROLLER_NAMESPACE_ATTRIBUTE, controllerNamespace);
    }

    /**
     * @return the actionName
     */
    public String getActionName() {
        return (String) getRequest().getAttribute(GrailsApplicationAttributes.ACTION_NAME_ATTRIBUTE);
    }

    /**
     * @return the controllerName
     */
    public String getControllerName() {
        return (String) getRequest().getAttribute(GrailsApplicationAttributes.CONTROLLER_NAME_ATTRIBUTE);
    }

    /**
     * @return the controllerClass
     */
    public GrailsControllerClass getControllerClass() {
        HttpServletRequest currentRequest = getRequest();
        GrailsControllerClass controllerClass = (GrailsControllerClass) currentRequest.getAttribute(GrailsApplicationAttributes.GRAILS_CONTROLLER_CLASS);
        if (controllerClass == null) {
            Object controllerNameObject = currentRequest.getAttribute(GrailsApplicationAttributes.CONTROLLER_NAME_ATTRIBUTE);
            if (controllerNameObject != null) {
                controllerClass = (GrailsControllerClass) getAttributes()
                                                            .getGrailsApplication()
                                                            .getArtefactByLogicalPropertyName(ControllerArtefactHandler.TYPE, controllerNameObject.toString());
                if (controllerClass != null) {
                    currentRequest.setAttribute(GrailsApplicationAttributes.GRAILS_CONTROLLER_CLASS, controllerClass);
                }
            }
        }
        return controllerClass;
    }

    /**
    * @return the controllerNamespace
    */
    public String getControllerNamespace() {
        return (String) getRequest().getAttribute(GrailsApplicationAttributes.CONTROLLER_NAMESPACE_ATTRIBUTE);
    }

    public void setRenderView(boolean renderView) {
        this.renderView = renderView;
    }

    /**
     * @return true if the view for this GrailsWebRequest should be rendered
     */
    public boolean isRenderView() {
        final HttpServletRequest currentRequest = getRequest();
        HttpServletResponse currentResponse = getCurrentResponse();
        return renderView &&
                !currentResponse.isCommitted() &&
                currentResponse.getStatus() < 300 &&
                currentRequest.getAttribute(REDIRECT_CALLED) == null;
    }

    /**
     * Whether the response has been rendered, as {@code render}, {@code respond} and {@code redirect} render it, or
     * committed, whatever its status, where {@link #isRenderView()} is also false for a status of 300 or more, such as
     * that of an error page.
     *
     * @return whether it has
     * @since 9.0
     */
    public boolean isResponseRendered() {
        return !renderView ||
                getCurrentResponse().isCommitted() ||
                getRequest().getAttribute(REDIRECT_CALLED) != null;
    }

    public String getId() {
        Object id = getParams().get(ID_PARAMETER);
        return id == null ? null : id.toString();
    }

    /**
     * Returns true if the current executing request is a flow request
     *
     * @return true if it is a flow request
     */
    public boolean isFlowRequest() {
        GrailsApplication application = getAttributes().getGrailsApplication();
        Object controllerClassObject = getControllerClass();
        GrailsControllerClass controllerClass = null;
        if (controllerClassObject instanceof GrailsControllerClass) {
            controllerClass = (GrailsControllerClass) controllerClassObject;
        }

        if (controllerClass == null) return false;

        String actionName = getActionName();
        if (actionName == null) actionName = controllerClass.getDefaultAction();
        if (actionName == null) return false;

        return false;
    }

    public void addParameterListener(ParameterCreationListener creationListener) {
        parameterCreationListeners.add(creationListener);
    }

    /**
     * Obtains the ApplicationContext object.
     *
     * @return The ApplicationContext
     */
    public ApplicationContext getApplicationContext() {
        return applicationContext == null ? getAttributes().getApplicationContext() : applicationContext;
    }

    /**
     * Obtains the PropertyEditorRegistry instance.
     * @return The PropertyEditorRegistry
     */
    public PropertyEditorRegistry getPropertyEditorRegistry() {
        final HttpServletRequest servletRequest = getRequest();
        PropertyEditorRegistry registry = (PropertyEditorRegistry) servletRequest.getAttribute(GrailsApplicationAttributes.PROPERTY_REGISTRY);
        if (registry == null) {
            registry = new PropertyEditorRegistrySupport();
            PropertyEditorRegistryUtils.registerCustomEditors(this, registry, RequestContextUtils.getLocale(servletRequest));
            servletRequest.setAttribute(GrailsApplicationAttributes.PROPERTY_REGISTRY, registry);
        }
        return registry;
    }

    /**
     * Looks up the GrailsWebRequest from the current request.
     * <p>
     * The web request bound to the current thread wins when it was built with this request or another
     * wrapper of the same request, so a task running alongside the request it was started during, which
     * is bound to a web request of its own, and the request thread each find their own, however the
     * request is wrapped. For any other request, the web request stored on it is returned, falling back
     * to the one bound to the thread.
     *
     * @param request The current request
     * @return The GrailsWebRequest
     */
    public static @Nullable GrailsWebRequest lookup(HttpServletRequest request) {
        GrailsWebRequest bound = lookup();
        if (bound != null && sameRequest(bound.getRequest(), request)) {
            return bound;
        }
        GrailsWebRequest webRequest = (GrailsWebRequest) request.getAttribute(GrailsApplicationAttributes.WEB_REQUEST);
        return webRequest == null ? bound : webRequest;
    }

    // Whether both are, or wrap, the same request the container created
    private static boolean sameRequest(ServletRequest first, ServletRequest second) {
        return first == second || innermost(first) == innermost(second);
    }

    private static ServletRequest innermost(ServletRequest request) {
        ServletRequest innermost = request;
        while (innermost instanceof ServletRequestWrapper wrapper) {
            innermost = wrapper.getRequest();
        }
        return innermost;
    }

    /**
     * Looks up the current Grails WebRequest instance
     * @return The GrailsWebRequest instance, or {@code null} when there is none or it is {@linkplain #isDetached()
     *         detached}
     */
    public static @Nullable GrailsWebRequest lookup() {
        GrailsWebRequest webRequest = null;
        RequestAttributes requestAttributes = RequestContextHolder.getRequestAttributes();
        if (requestAttributes instanceof GrailsWebRequest grailsWebRequest && !grailsWebRequest.isDetached()) {
            webRequest = grailsWebRequest;
        }
        return webRequest;
    }

    /**
     * Whether the request this web request was created for has completed while the web request is still bound to
     * a thread, as the web request of a task that outlives the request it was started during is. {@link #lookup()}
     * does not return a detached web request, so code that runs on behaves as it does outside a request.
     *
     * @return {@code false}, unless a subclass detaches the web request
     * @since 8.0.2
     */
    protected boolean isDetached() {
        return false;
    }

    /**
     * Sets the id of the request.
     * @param id The id
     */
    public void setId(Object id) {
        getParams().put(GrailsWebRequest.ID_PARAMETER, id);
    }

    public String getBaseUrl() {
        if (baseUrl == null) {
            HttpServletRequest request = getRequest();
            String scheme = request.getScheme();
            String forwardedScheme = request.getHeader("X-Forwarded-Proto");
            StringBuilder sb = new StringBuilder();
            sb.append(scheme).append("://").append(request.getServerName());

            int port = request.getServerPort();
            String forwardedPort = request.getHeader("X-Forwarded-Port");

            //ignore port append if the request was forwarded from a VIP as actual source port is now not known
            if (forwardedScheme == null && (("http".equals(scheme) && port != 80) || ("https".equals(scheme) && port != 443))) {
                sb.append(":").append(port);
            } else if (forwardedPort != null && (("http".equals(forwardedScheme) && !"80".equals(forwardedPort)) || ("https".equals(forwardedScheme) && !"443".equals(forwardedPort)))) {
                sb.append(":").append(forwardedPort);
            }

            String contextPath = request.getContextPath();
            if (contextPath != null) {
                sb.append(contextPath);
            }
            baseUrl = sb.toString();
        }
        return baseUrl;
    }

    public EncodingStateRegistry getEncodingStateRegistry() {
        if (encodingStateRegistry == null) {
            encodingStateRegistry = new DefaultEncodingStateRegistry();
        }
        return encodingStateRegistry;
    }

    private static final class DefaultEncodingStateRegistryLookup implements EncodingStateRegistryLookup {
        public EncodingStateRegistry lookup() {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup();
            return webRequest == null ? null : webRequest.getEncodingStateRegistry();
        }
    }

    static {
        EncodingStateRegistryLookupHolder.setEncodingStateRegistryLookup(new DefaultEncodingStateRegistryLookup());
    }

    /**
     * @return true if grails.views.filteringCodecForMimeType settings should be ignored for this request
     */
    public boolean isSkipFilteringCodec() {
        return skipFilteringCodec;
    }

    public void setSkipFilteringCodec(boolean skipCodec) {
        this.skipFilteringCodec = skipCodec;
    }

    public String getFilteringCodec() {
        return filteringEncoder != null ? filteringEncoder.getCodecIdentifier().getCodecName() : null;
    }

    public void setFilteringCodec(String codecName) {
        filteringEncoder = codecName != null ? CodecLookupHelper.lookupEncoder(attributes.getGrailsApplication(), codecName) : null;
    }

    public Encoder lookupFilteringEncoder() {
        if (filteringEncoder == null && applicationContext != null && applicationContext.containsBean(FilteringCodecsByContentTypeSettings.BEAN_NAME)) {
            filteringEncoder = applicationContext.getBean(FilteringCodecsByContentTypeSettings.BEAN_NAME, FilteringCodecsByContentTypeSettings.class).getEncoderForContentType(getResponse().getContentType());
        }
        return filteringEncoder;
    }

    public Encoder getFilteringEncoder() {
        return filteringEncoder;
    }

    public void setFilteringEncoder(Encoder filteringEncoder) {
        this.filteringEncoder = filteringEncoder;
    }
}
