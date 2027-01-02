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

package grails.config

import groovy.transform.CompileStatic

/**
 * Constants for names of settings in Grails
 *
 * <p>Compiled statically, because one constant is computed rather than written out and the interface
 * is initialized as an application starts: compiled dynamically, its {@code System.getProperty} call
 * was dispatched through a metaclass, which a native image cannot do for a JDK method nothing
 * registered.</p>
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@CompileStatic
interface Settings {

    /**
     *  The active Grails profile
     */
    String PROFILE = 'grails.profile'
    /**
     *  Packages to scan for Spring beans
     */
    String SPRING_BEAN_PACKAGES = 'grails.spring.bean.packages'
    /**
     * Whether to disable AspectJ explicitly
     */
    String SPRING_DISABLE_ASPECTJ = 'grails.spring.disable.aspectj.autoweaving'

    /**
     * Whether an application looks for the {@code @EventListener} methods of a bean only when its class, a
     * superclass or an interface declares a method carrying {@code @EventListener}, or an annotation meta-annotated
     * with it, and leaves out the beans whose artefact type {@link #SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES}
     * lists, logging a warning for each that declares a listener. Defaults to {@code false}: Spring looks at every
     * method of every bean.
     *
     * @since 10.0
     */
    String SPRING_EVENT_LISTENERS_PRE_CHECK = 'grails.spring.eventListeners.preCheck'

    /**
     * The Grails artefact types, such as {@code Controller} or {@code TagLib}, whose {@code @EventListener} methods
     * an application that turns on {@link #SPRING_EVENT_LISTENERS_PRE_CHECK} does not register. Defaults to
     * {@code Controller}; an empty list leaves out none.
     *
     * @since 10.0
     */
    String SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES = 'grails.spring.eventListeners.excludedArtefactTypes'
    /**
     * The prefix to use for property placeholders
     */
    String SPRING_PLACEHOLDER_PREFIX = 'grails.spring.placeholder.prefix'

    /**
     * Whether to enable Spring proxy based transaction management. Since {@code @Transactional} uses an AST transform, this makes Spring proxy based transaction management redundant.
     * However, if Spring proxies are prefer
     */
    String SPRING_TRANSACTION_MANAGEMENT = 'grails.spring.transactionManagement.proxies'

    /**
     * Whether the application context allows a bean definition to override another registered under the
     * same name. Maps to the Spring Boot {@code spring.main.allow-bean-definition-overriding} property;
     * Grails defaults it to {@code true} (Spring Boot defaults it to {@code false}).
     */
    String SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING = 'spring.main.allow-bean-definition-overriding'

    /**
     * Whether the application context allows circular references between beans. Maps to the Spring Boot
     * {@code spring.main.allow-circular-references} property, which defaults to {@code false} in Grails as
     * in Spring Boot, for an application and for the context of a unit test.
     */
    String SPRING_MAIN_ALLOW_CIRCULAR_REFERENCES = 'spring.main.allow-circular-references'

    /**
     * Which plugins to include in the plugin manager
     */
    String PLUGIN_INCLUDES = 'grails.plugin.includes'
    /**
     * Which plugins to exclude from the plugin manager
     */
    String PLUGIN_EXCLUDES = 'grails.plugin.excludes'

    /**
     * Whether to include the jsessionid in the rendered links
     **/
    String GRAILS_VIEWS_ENABLE_JSESSIONID = 'grails.views.enable.jsessionid'

    String VIEWS_FILTERING_CODEC_FOR_CONTENT_TYPE = 'grails.views.filteringCodecForContentType'

    /**
     * Default CSS class for {@code flash.message} alerts rendered by {@code <g:flashMessages />}.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_MESSAGE_CLASS = 'grails.views.gsp.flashMessages.messageClass'

    /**
     * Default icon class for {@code flash.message} alerts rendered by {@code <g:flashMessages />}.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_MESSAGE_ICON = 'grails.views.gsp.flashMessages.messageIcon'

    /**
     * Default CSS class for {@code flash.error} alerts rendered by {@code <g:flashMessages />}.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_ERROR_CLASS = 'grails.views.gsp.flashMessages.errorClass'

    /**
     * Default icon class for {@code flash.error} alerts rendered by {@code <g:flashMessages />}.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_ERROR_ICON = 'grails.views.gsp.flashMessages.errorIcon'

    /**
     * Default CSS class for {@code flash.warning} alerts rendered by {@code <g:flashMessages />}.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_WARNING_CLASS = 'grails.views.gsp.flashMessages.warningClass'

    /**
     * Default icon class for {@code flash.warning} alerts rendered by {@code <g:flashMessages />}.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_WARNING_ICON = 'grails.views.gsp.flashMessages.warningIcon'

    /**
     * Default ARIA role for alerts rendered by {@code <g:flashMessages />}.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_ROLE = 'grails.views.gsp.flashMessages.role'

    /**
     * Whether alerts rendered by {@code <g:flashMessages />} are dismissible by default.
     *
     * @since 7.1
     */
    String VIEWS_GSP_FLASH_MESSAGES_DISMISSIBLE = 'grails.views.gsp.flashMessages.dismissible'

    /**
     * Whether to disable caching of resources in GSP
     */
    String GSP_DISABLE_CACHING_RESOURCES = 'grails.gsp.disable.caching.resources'
    /**
     * Whether to enable GSP reload in production
     */
    String GSP_ENABLE_RELOAD = 'grails.gsp.enable.reload'

    /**
     * Thew views directory for GSP
     */
    String GSP_VIEWS_DIR = 'grails.gsp.view.dir'

    /**
     * The encoding to use for GSP views, defaults to UTF-8
     */
    String GSP_VIEW_ENCODING = 'grails.views.gsp.encoding'

    /**
     * Pattern to use for class scanning
     */
    String CLASS_RESOURCE_PATTERN = '/**/*.class'

    /**
     * The default configured constraints for the application
     */
    String GORM_DEFAULT_CONSTRAINTS = 'grails.gorm.default.constraints'

    /**
     * Whether an unconstrained persistent property is nullable by default
     */
    String GORM_DEFAULT_NULLABLE = 'grails.gorm.default.nullable'

    /**
     * Whether to autowire instances
     */
    String GORM_AUTOWIRE_INSTANCES = 'grails.gorm.autowire'

    /**
     * Whether to translate GORM events into reactor events
     */
    String GORM_REACTOR_EVENTS = 'grails.gorm.reactor.events'
    /**
     * The configured mime types
     */
    String MIME_TYPES = 'grails.mime.types'
    /**
     * Whether a configured {@code grails.mime.types} map is merged over the built-in defaults
     * (adding any extension it does not declare) rather than replacing them. Defaults to {@code false},
     * preserving the historical behaviour where a declared map fully replaces the defaults.
     */
    String MIME_TYPES_MERGE_DEFAULTS = 'grails.mime.mergeDefaults'
    /**
     * Whether to use the accept header for content negotiation
     */
    String MIME_USE_ACCEPT_HEADER = 'grails.mime.use.accept.header'

    /**
     * Which user agents should have accept header processing disabled
     */
    String MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS = 'grails.mime.disable.accept.header.userAgents'

    /**
     * XHR requests will ignore MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS by default, enable to override default
     */
    String MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS_XHR = 'grails.mime.disable.accept.header.userAgentsXhr'

    /**
     * Whether {@code request.format}, {@code response.format}, {@code withFormat} and the format {@code respond} writes
     * in are resolved with Spring MVC's content negotiation manager, which also applies the {@code grails.mime} rules
     * Grails keeps to what Spring MVC writes for the requests a URL mapping handles, rather than by Grails' own rules.
     * Defaults to {@link #MIME_NEGOTIATION_SPRING_DEFAULT}.
     *
     * @since 9.0
     */
    String MIME_NEGOTIATION_SPRING = 'grails.mime.negotiation.spring'

    /**
     * The default of {@link #MIME_NEGOTIATION_SPRING}, as a property placeholder reads it: {@code true} from Grails 10,
     * and {@code false} in Grails 9. Set the setting to {@code false} to keep Grails' own rules.
     *
     * @since 9.0
     */
    String MIME_NEGOTIATION_SPRING_DEFAULT = 'true'

    /**
     * The default scope for controllers
     */
    String CONTROLLERS_DEFAULT_SCOPE = 'grails.controllers.defaultScope'

    /**
     * Whether Spring MVC writes any value of a controller action annotated {@code @ResponseBody}, or of an action of a
     * controller annotated so, directly or with an annotation such as {@code @RestController}, as the body of the
     * response, as it writes the value of a handler method annotated so, where Grails 8 ignored the annotation and
     * rendered the action's view for a model. The values Spring MVC writes as the response whatever a handler method is
     * annotated with, such as a {@code ResponseEntity} or a {@code ProblemDetail}, are written whatever it says.
     * Defaults to {@link #CONTROLLERS_RESPONSE_BODY_DEFAULT}.
     *
     * @since 9.0
     */
    String CONTROLLERS_RESPONSE_BODY = 'grails.controllers.responseBody'

    /**
     * The default of {@link #CONTROLLERS_RESPONSE_BODY}, as a property placeholder reads it: {@code false} in Grails 9,
     * and {@code true} from Grails 10.
     *
     * @since 9.0
     */
    String CONTROLLERS_RESPONSE_BODY_DEFAULT = 'false'

    /**
     * The encoding of the character encoding filter.
     *
     * @deprecated since 9.0, for removal. Spring Boot registers the character encoding filter; configure
     * {@code spring.servlet.encoding.charset} instead.
     */
    @Deprecated(since = '9.0', forRemoval = true)
    String FILTER_ENCODING = 'grails.filter.encoding'

    /**
     * Whether the character encoding filter overrides the encoding of the request and the response.
     *
     * @deprecated since 9.0, for removal. Spring Boot registers the character encoding filter; configure
     * {@code spring.servlet.encoding.force} instead.
     */
    @Deprecated(since = '9.0', forRemoval = true)
    String FILTER_FORCE_ENCODING = 'grails.filter.forceEncoding'

    /**
     * The converter to use for creating URL tokens in URL mapping. Defaults to camel case.
     */
    String WEB_URL_CONVERTER = 'grails.web.url.converter'

    /**
     * Whether to validate wildcard-captured URL mapping variables ($controller, $action, $namespace)
     * against registered controller artefacts. When enabled, a wildcard capture that does not match
     * a registered controller or action will cause the mapping to be skipped, allowing the next
     * mapping to be tried. Defaults to {@code true}.
     *
     * @since 7.1
     */
    String URL_MAPPING_VALIDATE_WILDCARDS = 'grails.urlmapping.validateWildcards'

    /**
     * Whether to cache links generated by the link generator
     */
    String WEB_LINK_GENERATOR_USE_CACHE = 'grails.web.linkGenerator.useCache'

    /**
     * The path to the Grails servlet. Defaults to '/'
     */
    String WEB_SERVLET_PATH = 'grails.web.servlet.path'

    /**
     * Whether to remove Spring Boot's {@code defaultViewResolver} bean so Grails' own view
     * resolution is used. Defaults to true
     */
    String WEB_REMOVE_DEFAULT_VIEW_RESOLVER_BEAN = 'grails.web.removeDefaultViewResolverBean'

    /**
     * Whether to remove Spring Boot's welcome-page handler mappings so Grails' own URL mappings
     * own the root path ('/') rather than a static {@code index.html} being served for it.
     * Defaults to true
     */
    String WEB_REMOVE_WELCOME_PAGE_MAPPING = 'grails.web.removeWelcomePageMapping'

    /**
     * Whether to register Grails' hidden HTTP method filter, which rewrites a {@code POST} carrying a
     * {@code _method} parameter or an {@code X-HTTP-Method-Override} header before the request reaches the
     * dispatcher. Defaults to false as of Grails 8: the filter reads a request parameter ahead of the
     * dispatcher, which forces the servlet container to parse a {@code multipart/form-data} body before the
     * request has been routed or authenticated. Browser forms are unaffected -- the {@code _method}
     * parameter is resolved inside the dispatcher instead. Set to true to restore the filter
     *
     * @since 8.0
     */
    String WEB_HIDDEN_METHOD_FILTER_ENABLED = 'grails.web.hiddenmethod.filter.enabled'

    /**
     * The URL of the server
     */
    String SERVER_URL = 'grails.serverURL'

    /**
     * The suffix used during scaffolding for the domain
     */
    String SCAFFOLDING_DOMAIN_SUFFIX = 'grails.scaffolding.templates.domainSuffix'

    /**
     * The amount of time to cache static resource requests
     */
    String RESOURCES_CACHE_PERIOD = 'grails.resources.cachePeriod'

    /**
     * Whether serving static HTML pages from src/main/resources/public is enabled
     */
    String RESOURCES_ENABLED = 'grails.resources.enabled'

    /**
     * The path pattern to serve static resources under
     */
    String RESOURCES_PATTERN = 'grails.resources.pattern'

    /**
     * The default pattern for static resources
     */
    String DEFAULT_RESOURCE_PATTERN = '/static/**'

    /**
     * The default servlet path
     */
    String DEFAULT_WEB_SERVLET_PATH = '/*'

    /**
     * The default servlet path
     */
    String DEFAULT_TOMCAT_SERVLET_PATH = '/'

    /**
     * The default encoding
     */
    String DEFAULT_ENCODING = System.getProperty('file.encoding', 'UTF-8')

    /**
     * Whether to log request parameters in the console
     */
    String SETTING_LOG_REQUEST_PARAMETERS = 'grails.exceptionresolver.logRequestParameters'
    /**
     * The parameters to exclude from logging
     */
    String SETTING_EXCEPTION_RESOLVER_PARAM_EXCLUDES = 'grails.exceptionresolver.params.exclude'
    /**
     * Whether the exception resolver should also emit the exception on the separate
     * {@code StackTrace} logger in addition to its own request-context log entry.
     * Defaults to {@code false}; set to {@code true} to restore the historical two-logger
     * behaviour, which allows routing the trace to a separate appender via logback config.
     */
    String SETTING_LOG_FULL_STACKTRACE = 'grails.exceptionresolver.logFullStackTrace'
    /**
     * Whether the exception resolver should append the current auditor (resolved via a
     * registered {@code org.grails.datastore.gorm.timestamp.AuditorAware} bean) to the
     * exception log line. Defaults to {@code true}; set to {@code false} to keep user
     * identifiers out of exception logs. When no {@code AuditorAware} bean is registered
     * the log line is unchanged regardless of this setting.
     */
    String SETTING_LOG_AUDITOR = 'grails.exceptionresolver.logAuditor'
    /**
     * Whether the exception resolver should append the remote client address
     * ({@link jakarta.servlet.http.HttpServletRequest#getRemoteAddr()}) to the exception
     * log line. Defaults to {@code false}; set to {@code true} to include client addresses
     * in exception logs. Behind a reverse proxy, configure the servlet container
     * (for example Spring Boot's {@code server.forward-headers-strategy}) so that
     * {@code remoteAddr} reflects the real client IP.
     */
    String SETTING_LOG_REMOTE_ADDR = 'grails.exceptionresolver.logRemoteAddr'
    /**
     * Whether {@link org.grails.exceptions.reporting.DefaultStackTraceFilterer#filter(Throwable)}
     * should emit the unfiltered stack trace to the dedicated {@code StackTrace} logger as a
     * side effect, before trimming the trace in place. Defaults to {@code true} to preserve
     * historical behaviour — non-resolver callers (for example {@code GrailsUtil.sanitizeRootCause},
     * {@code GroovyPageView.deepSanitize}, custom plugin code) that previously relied on this
     * side-effect emission continue to produce {@code StackTrace} entries. Set to {@code false}
     * to disable the side-effect emission and rely solely on {@link #SETTING_LOG_FULL_STACKTRACE}
     * for resolver-driven emission.
     */
    String SETTING_LOG_FULL_STACKTRACE_ON_FILTER = 'grails.exceptionresolver.logFullStackTraceOnFilter'

    /**
     * Whether an exception a controller action throws is resolved first by the {@code @ExceptionHandler} methods Spring
     * MVC resolves those of a handler method with: those of the controller's class and of the {@code @ControllerAdvice}
     * beans that apply to it, Spring Boot's handler of {@code spring.mvc.problemdetails.enabled} among them, ahead of
     * Spring MVC's other exception resolvers and of the Grails exception resolver, which resolve one none of them handles.
     * Defaults to {@link #SETTING_EXCEPTION_RESOLVER_SPRING_HANDLERS_DEFAULT}.
     *
     * @since 9.0
     */
    String SETTING_EXCEPTION_RESOLVER_SPRING_HANDLERS = 'grails.exceptionresolver.springHandlers'

    /**
     * The default of {@link #SETTING_EXCEPTION_RESOLVER_SPRING_HANDLERS}, as a property placeholder reads it: {@code false}
     * in Grails 9, and {@code true} from Grails 10.
     *
     * @since 9.0
     */
    String SETTING_EXCEPTION_RESOLVER_SPRING_HANDLERS_DEFAULT = 'false'

    /**
     * Whether an exception a controller action throws, that no {@code @ExceptionHandler} method handles, is written as an
     * RFC 9457 problem, as Spring MVC writes one with {@code ProblemDetailsConfigurer.renderUnhandledExceptions}, except
     * to a client that prefers HTML or where a URL mapping names the exception, which the Grails exception resolver
     * resolves as without it. It turns on {@link #SETTING_EXCEPTION_RESOLVER_SPRING_HANDLERS} unless the application sets
     * that, since a problem is the last resort after those methods. Defaults to {@code false}.
     *
     * @since 9.0
     */
    String SETTING_EXCEPTION_RESOLVER_PROBLEM_DETAILS = 'grails.exceptionresolver.problemDetails'

    /**
     * The class to use for stacktrace filtering. Should be an instanceof {@link org.grails.exceptions.reporting.StackTraceFilterer}
     */
    String SETTING_LOGGING_STACKTRACE_FILTER_CLASS = 'grails.logging.stackTraceFiltererClass'
    /**
     * Whether to use the legacy JSON builder
     */
    String SETTING_LEGACY_JSON_BUILDER = 'grails.json.legacy.builder'
    /**
     * Whether to execute Bootstrap classes
     */
    String SETTING_SKIP_BOOTSTRAP = 'grails.bootstrap.skip'
    /**
     * Whether Groovy looks for a custom metaclass, a class named
     * {@code groovy.runtime.metaclass.<class name>MetaClass}, each time it creates the metaclass of a
     * class. Unset, the application turns the lookup off while it runs unless the class path has a
     * {@code groovy.runtime.metaclass} package; {@code true} leaves the lookup on, and {@code false}
     * turns it off whatever the class path has.
     *
     * @since 10.0
     */
    String GROOVY_CUSTOM_METACLASS_LOOKUP = 'grails.groovy.customMetaClassLookup'

    /**
     * Whether an application creates the Groovy metaclasses of its artefact classes on a few threads
     * of their own while it starts, so that the thread that starts it finds them created. The threads
     * create the metaclasses without initializing the artefact classes, and stop once the application
     * context is refreshed, or when it closes or fails to start. Defaults to {@code false}.
     *
     * @since 10.0
     */
    String GROOVY_METACLASS_WARMUP = 'grails.groovy.metaClassWarmup'

    /**
     * Whether an application reads the class files of its packages, to find its artefact classes, on a few threads of
     * their own while it loads its plugins, rather than on the thread that starts it once the plugins are loaded. The
     * threads load the classes they find without initializing them, and stop once the scan is done, or when the
     * application context closes or fails to start. Defaults to {@code false}.
     *
     * @since 10.0
     */
    String CLASS_SCAN_PARALLEL = 'grails.classScan.parallel'

    /**
     * Whether to load cors configuration via a filter (true) or interceptor(false)
     */
    String SETTING_CORS_FILTER = 'grails.cors.filter'

    String TRIM_STRINGS = 'grails.databinding.trimStrings'

    String CONVERT_EMPTY_STRINGS_TO_NULL = 'grails.databinding.convertEmptyStringsToNull'

    String AUTO_GROW_COLLECTION_LIMIT = 'grails.databinding.autoGrowCollectionLimit'

    String DATE_FORMATS = 'grails.databinding.dateFormats'

    String DATE_LENIENT_PARSING = 'grails.databinding.dateParsingLenient'

    String DATABINDING_DENY_BY_DEFAULT = 'grails.databinding.denyByDefault'

    /**
     * Whether JSON request bodies are bound as the application's Jackson mapper parses them, rather than with the legacy
     * parser. Defaults to {@link #DATABINDING_JSON_JACKSON_DEFAULT}.
     *
     * @since 9.0
     */
    String DATABINDING_JSON_JACKSON = 'grails.databinding.json.jackson'

    /**
     * The default of {@link #DATABINDING_JSON_JACKSON}, as a property placeholder reads it: {@code false} in Grails 9,
     * and {@code true} from Grails 10.
     *
     * @since 9.0
     */
    String DATABINDING_JSON_JACKSON_DEFAULT = 'false'

    /**
     * Whether {@code respond} writes JSON with Spring MVC's message converters, rather than with the legacy JSON
     * converter. Defaults to {@link #WEB_RENDERING_JSON_SPRING_DEFAULT}.
     *
     * @since 9.0
     */
    String WEB_RENDERING_JSON_SPRING = 'grails.web.rendering.json.spring'

    /**
     * The default of {@link #WEB_RENDERING_JSON_SPRING}, as a property placeholder reads it: {@code false} in Grails 9,
     * and {@code true} from Grails 10.
     *
     * @since 9.0
     */
    String WEB_RENDERING_JSON_SPRING_DEFAULT = 'false'

    /**
     * Whether {@code respond} writes ordinary beans as XML with Spring MVC's message converters, rather than with the
     * legacy XML converter. Defaults to {@link #WEB_RENDERING_XML_SPRING_DEFAULT}.
     *
     * @since 9.0
     */
    String WEB_RENDERING_XML_SPRING = 'grails.web.rendering.xml.spring'

    /**
     * The default of {@link #WEB_RENDERING_XML_SPRING}, as a property placeholder reads it: {@code false} until legacy XML
     * conversion is removed.
     *
     * @since 9.0
     */
    String WEB_RENDERING_XML_SPRING_DEFAULT = 'false'

    /**
     * Whether message bundles contributed by plugins participate, both in message resolution and in
     * the locales offered by a language selector. Defaults to {@code true}.
     *
     * <p>Bundle caching, encoding and locale fallback are Spring Boot's {@code spring.messages.*}
     * properties.</p>
     */
    String I18N_INCLUDE_PLUGIN_BUNDLES = 'grails.i18n.include-plugin-bundles'

    /**
     * How long, in seconds, resolved message bundles are cached.
     *
     * <p>Still honoured as a temporary upgrade aid, and — as before — only when reload is enabled.
     * It is translated into {@code spring.messages.cache-duration}, which an application that sets it
     * explicitly always wins with.</p>
     *
     * @deprecated since 8.0, for removal. Spring Boot owns the message source; configure
     * {@code spring.messages.cache-duration} instead.
     */
    @Deprecated(since = '8.0', forRemoval = true)
    String I18N_CACHE_SECONDS = 'grails.i18n.cache.seconds'

    /**
     * The locale resolution strategy: {@code session} (default), {@code cookie},
     * {@code acceptHeader} or {@code fixed}. The {@code acceptHeader} and {@code fixed}
     * resolvers are read-only, so the {@code ?lang=} switch is disabled for them.
     */
    String I18N_LOCALE_RESOLVER = 'grails.i18n.localeResolver'
}
