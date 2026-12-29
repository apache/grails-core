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

import java.util.List;

import grails.core.GrailsApplication;
import grails.core.GrailsClass;
import org.grails.commons.DefaultGrailsCodecClass;
import org.grails.encoder.impl.HTML4Codec;
import org.grails.encoder.impl.HTMLJSCodec;
import org.grails.encoder.impl.JavaScriptCodec;
import org.grails.encoder.impl.RawCodec;
import org.grails.plugins.codecs.HTMLCodec;
import org.grails.plugins.codecs.URLCodec;

/**
 * The codec artefacts of a Spring Boot application, which has no plugin to provide them: the ones
 * the codecs plugin provides a Grails application. Kept apart from
 * {@link StandaloneGrailsApplication} so that the codecs module is loaded only when it is on the
 * class path.
 */
final class StandaloneCodecs {

    private static final List<Class<?>> CODECS = List.of(
            HTMLCodec.class,
            HTML4Codec.class,
            JavaScriptCodec.class,
            HTMLJSCodec.class,
            URLCodec.class,
            RawCodec.class);

    private StandaloneCodecs() {
    }

    static GrailsClass[] codecs(GrailsApplication grailsApplication) {
        GrailsClass[] codecs = new GrailsClass[CODECS.size()];
        for (int i = 0; i < codecs.length; i++) {
            DefaultGrailsCodecClass codec = new DefaultGrailsCodecClass(CODECS.get(i));
            codec.setGrailsApplication(grailsApplication);
            codecs[i] = codec;
        }
        return codecs;
    }
}
