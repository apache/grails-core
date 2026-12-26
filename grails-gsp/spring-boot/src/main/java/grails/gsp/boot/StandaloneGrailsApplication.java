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
package grails.gsp.boot;

import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.Resource;
import org.springframework.util.ClassUtils;

import grails.config.Config;
import grails.core.ArtefactHandler;
import grails.core.ArtefactInfo;
import grails.core.GrailsClass;
import org.grails.commons.CodecArtefactHandler;
import org.grails.config.PropertySourcesConfig;
import org.grails.core.AbstractGrailsApplication;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.taglib.encoder.OutputEncodingSettings;

public class StandaloneGrailsApplication extends AbstractGrailsApplication {

    private static final boolean CODECS_PRESENT = ClassUtils.isPresent(
            "org.grails.commons.DefaultGrailsCodecClass", StandaloneGrailsApplication.class.getClassLoader());

    private static final String EXPRESSION_CODEC_SETTING =
            OutputEncodingSettings.CONFIG_PROPERTY_GSP_CODECS + '.' + OutputEncodingSettings.EXPRESSION_CODEC_NAME;

    public Config getConfig() {
        if (config == null) {
            if (parentContext != null) {
                org.springframework.core.env.Environment environment = parentContext.getEnvironment();
                if (environment instanceof ConfigurableEnvironment) {
                    MutablePropertySources propertySources = ((ConfigurableEnvironment) environment).getPropertySources();
                    this.config = new PropertySourcesConfig(propertySources);
                } else {
                    this.config = new PropertySourcesConfig();
                }
            } else {
                this.config = new PropertySourcesConfig();
            }
            setConfig(this.config);
        }
        return config;
    }

    @Override
    public Class[] getAllClasses() {
        return new Class[0];
    }

    @Override
    public Class[] getAllArtefacts() {
        return new Class[0];
    }

    @Override
    public MappingContext getMappingContext() {
        return null;
    }

    @Override
    public void setMappingContext(MappingContext mappingContext) {}

    @Override
    public void refresh() {}

    @Override
    public void rebuild() {}

    @Override
    public Resource getResourceForClass(Class theClazz) {
        return null;
    }

    @Override
    public boolean isArtefact(Class theClazz) {
        return false;
    }

    @Override
    public boolean isArtefactOfType(String artefactType, Class theClazz) {
        return false;
    }

    @Override
    public boolean isArtefactOfType(String artefactType, String className) {
        return false;
    }

    @Override
    public GrailsClass getArtefact(String artefactType, String name) {
        return null;
    }

    @Override
    public ArtefactHandler getArtefactType(Class theClass) {
        return null;
    }

    @Override
    public ArtefactInfo getArtefactInfo(String artefactType) {
        return null;
    }

    @Override
    public GrailsClass[] getArtefacts(String artefactType) {
        if (CODECS_PRESENT && CodecArtefactHandler.TYPE.equals(artefactType) && selectsExpressionCodec()) {
            return StandaloneCodecs.codecs(this);
        }
        return new GrailsClass[0];
    }

    /**
     * Whether the application chooses a codec for expressions, which makes the codecs a Grails
     * application has available to it. GSP names the HTML codec for expressions when nothing is
     * chosen, and a Spring Boot application had no codecs to find it with, so it wrote expressions
     * unencoded; that stays so until it chooses one. The setting is read as GSP reads it: the
     * expression setting, otherwise grails.views.default.codec. A blank value or none chooses none,
     * so a page compiled at build time, which names the HTML codec, still finds no codec.
     */
    private boolean selectsExpressionCodec() {
        Config config = getConfig();
        String codec = config.getProperty(EXPRESSION_CODEC_SETTING, String.class);
        if (codec == null) {
            codec = config.getProperty(OutputEncodingSettings.CONFIG_PROPERTY_DEFAULT_CODEC, String.class);
        }
        return codec != null && !codec.isBlank() && !"none".equalsIgnoreCase(codec.trim());
    }

    @Override
    public GrailsClass getArtefactForFeature(String artefactType, Object featureID) {
        return null;
    }

    @Override
    public GrailsClass addArtefact(String artefactType, Class artefactClass) {
        return null;
    }

    @Override
    public GrailsClass addArtefact(String artefactType, GrailsClass artefactGrailsClass) {
        return null;
    }

    @Override
    public void registerArtefactHandler(ArtefactHandler handler) {}

    @Override
    public boolean hasArtefactHandler(String type) {
        return false;
    }

    @Override
    public ArtefactHandler[] getArtefactHandlers() {
        return new ArtefactHandler[0];
    }

    @Override
    public void initialise() {}

    @Override
    public boolean isInitialised() {
        return false;
    }

    @Override
    public GrailsClass getArtefactByLogicalPropertyName(String type, String logicalName) {
        return null;
    }

    @Override
    public void addArtefact(Class artefact) {}

    @Override
    public void addOverridableArtefact(Class artefact) {}

    @Override
    public ArtefactHandler getArtefactHandler(String type) {
        return null;
    }
}
