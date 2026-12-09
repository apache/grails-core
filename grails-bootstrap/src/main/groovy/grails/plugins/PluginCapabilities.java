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
package grails.plugins;

/**
 * Canonical capability identifiers declared by Grails framework plugins via
 * {@link grails.plugins.metadata.GrailsPluginDescriptor#provides()}.
 *
 * <p>Plugins can depend on, order against, or conditionally activate on these logical capabilities
 * rather than coupling to a specific implementation plugin name (for example,
 * {@code @GrailsPluginDescriptor(requires = {PluginCapabilities.GORM})} or
 * {@code @ConditionalOnPlugin(capabilities = PluginCapabilities.SECURITY)}).</p>
 *
 * @since 10.0
 */
public final class PluginCapabilities {

    /**
     * Prefix used in {@link grails.plugins.metadata.GrailsPluginDescriptor#after()} and
     * {@link grails.plugins.metadata.GrailsPluginDescriptor#before()} to order against all
     * active providers of a logical capability (for example {@code "capability:gorm"}).
     *
     * @since 10.0
     */
    public static final String CAPABILITY_PREFIX = "capability:";

    /** Core Grails runtime ({@code core}). */
    public static final String CORE = "core";

    /** Any GORM implementation ({@code hibernate}, {@code mongodb}, {@code neo4j}, etc.). */
    public static final String GORM = "gorm";

    /** Any Grails datastore implementation. */
    public static final String DATASTORE = "datastore";

    /** JPA / Hibernate persistence ({@code hibernate}). */
    public static final String JPA = "jpa";

    /** JDBC DataSource configuration ({@code dataSource}). */
    public static final String DATASOURCE = "datasource";

    /** Database schema migration support ({@code databaseMigration}). */
    public static final String DATABASE_MIGRATION = "database-migration";

    /** Domain class artefact support ({@code domainClass}). */
    public static final String DOMAIN_CLASS = "domain-class";

    /** Request/object data binding ({@code dataBinding}). */
    public static final String DATA_BINDING = "data-binding";

    /** Grails Web MVC controllers ({@code controllers}). */
    public static final String WEB_MVC = "web-mvc";

    /** URL mappings ({@code urlMappings}). */
    public static final String URL_MAPPINGS = "url-mappings";

    /** Controller interceptors ({@code interceptors}). */
    public static final String INTERCEPTORS = "interceptors";

    /** REST content negotiation and responders ({@code restResponder}). */
    public static final String REST = "rest";

    /** Any Grails view rendering engine ({@code groovyPages}, {@code jsonView}, {@code markupView}). */
    public static final String VIEWS = "views";

    /** Groovy Server Pages ({@code groovyPages}). */
    public static final String GSP = "gsp";

    /** JSON Views ({@code jsonView}). */
    public static final String JSON_VIEWS = "json-views";

    /** Markup Views ({@code markupView}). */
    public static final String MARKUP_VIEWS = "markup-views";

    /** Page layout decoration ({@code layout}, {@code sitemesh3}). */
    public static final String LAYOUT = "layout";

    /** Grails service artefacts ({@code services}). */
    public static final String SERVICES = "services";

    /** Internationalization and message bundles ({@code i18n}). */
    public static final String I18N = "i18n";

    /** Encoding/decoding codecs ({@code codecs}). */
    public static final String CODECS = "codecs";

    /** JSON/XML converters ({@code converters}). */
    public static final String CONVERTERS = "converters";

    /** MIME type resolution ({@code mimeTypes}). */
    public static final String MIME_TYPES = "mime-types";

    /** XML marshalling and rendering ({@code xml}). */
    public static final String XML = "xml";

    /** Caching abstraction ({@code cache}). */
    public static final String CACHING = "caching";

    /** Event bus ({@code eventBus}). */
    public static final String EVENTS = "events";

    /** Async controller/request support ({@code controllersAsync}). */
    public static final String ASYNC = "async";

    /** Job scheduling ({@code quartz}). */
    public static final String SCHEDULING = "scheduling";

    /** Outbound email ({@code mail}). */
    public static final String MAIL = "mail";

    /** Redis integration ({@code redis}). */
    public static final String REDIS = "redis";

    /** Spring AI integration ({@code springAi}). */
    public static final String AI = "ai";

    /** GraphQL API support ({@code gormGraphql}). */
    public static final String GRAPHQL = "graphql";

    /** OpenAPI specification generation ({@code openApi}). */
    public static final String OPENAPI = "openapi";

    /** Dynamic/static scaffolding ({@code scaffolding}). */
    public static final String SCAFFOLDING = "scaffolding";

    /** Form fields rendering ({@code fields}). */
    public static final String FIELDS = "fields";

    /** Core security support ({@code springSecurityCore}). */
    public static final String SECURITY = "security";

    /** Access Control List security ({@code springSecurityAcl}). */
    public static final String SECURITY_ACL = "security-acl";

    /** REST token security ({@code springSecurityRest}). */
    public static final String SECURITY_REST = "security-rest";

    /** Security UI ({@code springSecurityUi}). */
    public static final String SECURITY_UI = "security-ui";

    /** OAuth2 security ({@code springSecurityOauth2}). */
    public static final String SECURITY_OAUTH2 = "security-oauth2";

    /** LDAP security ({@code springSecurityLdap}). */
    public static final String SECURITY_LDAP = "security-ldap";

    /** CAS security ({@code springSecurityCas}). */
    public static final String SECURITY_CAS = "security-cas";

    /** REST token storage backend (GORM, cache, Memcached, Redis). */
    public static final String SECURITY_TOKEN_STORAGE = "security-token-storage";

    /** Embedded servlet container customization ({@code undertow}). */
    public static final String SERVLET_CONTAINER = "servlet-container";

    /** Browser functional testing ({@code geb}). */
    public static final String FUNCTIONAL_TESTING = "functional-testing";

    private PluginCapabilities() {
    }
}
