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
package org.grails.plugins.codecs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.springframework.context.ApplicationContext;
import org.springframework.core.OrderComparator;

import grails.config.Config;
import grails.core.GrailsApplication;
import grails.core.GrailsClass;
import grails.core.support.GrailsApplicationAware;
import org.grails.commons.CodecArtefactHandler;
import org.grails.commons.DefaultGrailsCodecClass;
import org.grails.commons.GrailsCodecClass;
import org.grails.encoder.impl.BasicCodecLookup;
import org.grails.encoder.impl.HTML4Codec;
import org.grails.encoder.impl.HTMLJSCodec;
import org.grails.encoder.impl.JavaScriptCodec;
import org.grails.encoder.impl.RawCodec;

/**
 * @author Lari Hotari
 * @since 2.3
 */
public class DefaultCodecLookup extends BasicCodecLookup implements GrailsApplicationAware {

    /**
     * The codecs every application has: the codec artefacts the codecs plugin provides. A Spring
     * Boot application that renders GSP views without the Grails plugin system has no codec
     * artefacts, and this lookup registers these for it once it sets a codec with one of the
     * grails.views.gsp.codecs.* settings, grails.views.default.codec or grails.views.gsp.htmlcodec.
     * Until then it registers none, and GSP writes every expression as it is, although its own
     * default names the HTML codec.
     */
    public static final List<Class<?>> DEFAULT_CODECS = List.of(
            HTMLCodec.class,
            HTML4Codec.class,
            JavaScriptCodec.class,
            HTMLJSCodec.class,
            URLCodec.class,
            RawCodec.class);

    /**
     * The settings that choose a codec. An application without codec artefacts that sets any of
     * them gets the {@link #DEFAULT_CODECS}.
     */
    private static final List<String> CODEC_SETTINGS = List.of(
            "grails.views.gsp.codecs.expression",
            "grails.views.gsp.codecs.scriptlet",
            "grails.views.gsp.codecs.staticparts",
            "grails.views.gsp.codecs.taglib",
            "grails.views.gsp.codecs.taglibdefault",
            "grails.views.default.codec",
            HTMLCodec.CONFIG_PROPERTY_GSP_HTMLCODEC);

    protected ApplicationContext applicationContext;
    protected GrailsApplication grailsApplication;

    public DefaultCodecLookup(GrailsApplication grailsApplication) {
        Objects.requireNonNull(grailsApplication);
        this.grailsApplication = grailsApplication;
        this.applicationContext = grailsApplication.getMainContext();
    }

    public DefaultCodecLookup() {
    }

    protected void registerCodecs() {
        List<GrailsClass> codecs = Arrays.asList(grailsApplication.getArtefacts(CodecArtefactHandler.TYPE));
        if (codecs.isEmpty() && setsCodec()) {
            codecs = defaultCodecs();
        }
        Collections.sort(codecs, OrderComparator.INSTANCE);
        Collections.reverse(codecs);
        for (GrailsClass grailsClass : codecs) {
            registerCodec((GrailsCodecClass) grailsClass);
        }
    }

    private boolean setsCodec() {
        Config config = grailsApplication.getConfig();
        if (config == null) {
            return false;
        }
        for (String setting : CODEC_SETTINGS) {
            if (config.getProperty(setting, String.class) != null) {
                return true;
            }
        }
        return false;
    }

    private List<GrailsClass> defaultCodecs() {
        List<GrailsClass> codecs = new ArrayList<>(DEFAULT_CODECS.size());
        for (Class<?> codecClass : DEFAULT_CODECS) {
            DefaultGrailsCodecClass codec = new DefaultGrailsCodecClass(codecClass);
            codec.setGrailsApplication(grailsApplication);
            codecs.add(codec);
        }
        return codecs;
    }

    public void registerCodec(GrailsCodecClass grailsClass) {
        grailsClass.configureCodecMethods();
        registerCodecFactory(grailsClass);
    }

    public void setGrailsApplication(GrailsApplication grailsApplication) {
        Objects.requireNonNull(grailsApplication);
        this.grailsApplication = grailsApplication;
        this.applicationContext = grailsApplication.getMainContext();
    }
}
