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
package org.grails.encoder;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationContext;

import grails.core.GrailsApplication;

public class CodecLookupHelper {
    private static final Logger log = LoggerFactory.getLogger(CodecLookupHelper.class);
    /**
     * The most codec names reported. A name can come from a request value, through encodeAs,
     * withCodec or applyCodec, so the names remembered are capped.
     */
    private static final int MAX_UNKNOWN_CODECS_REPORTED = 100;
    private static final int MAX_REPORTED_NAME_LENGTH = 100;
    private static final Set<String> UNKNOWN_CODECS_REPORTED = ConcurrentHashMap.newKeySet();

    private CodecLookupHelper() {
    }

    /**
     * Lookup encoder.
     *
     * @param grailsApplication the grailsApplication instance
     * @param codecName the codec name
     * @return the encoder instance
     */
    public static Encoder lookupEncoder(GrailsApplication grailsApplication, String codecName) {
        ApplicationContext ctx = grailsApplication != null ? grailsApplication.getMainContext() : null;
        if (ctx != null) {
            try {
                CodecLookup codecLookup = ctx.getBean("codecLookup", CodecLookup.class);
                Encoder encoder = codecLookup.lookupEncoder(codecName);
                if (encoder == null && codecName != null && !codecName.isEmpty()) {
                    reportUnknownCodec(codecName, codecLookup);
                }
                return encoder;
            } catch (NoSuchBeanDefinitionException e) {
                // ignore missing codecLookup bean in tests
                log.debug("codecLookup bean is missing from test context.", e);
            }
        }
        return null;
    }

    private static void reportUnknownCodec(String codecName, CodecLookup codecLookup) {
        if (UNKNOWN_CODECS_REPORTED.size() < MAX_UNKNOWN_CODECS_REPORTED && UNKNOWN_CODECS_REPORTED.add(codecName)) {
            // output the codec should have encoded is not encoded with it, which for an HTML codec is a
            // script injection risk
            log.warn("No codec named '{}' is registered with {}; output is not encoded with it",
                    printable(codecName), codecLookup.getClass().getName());
        }
    }

    /** The name as it can be logged: without the characters that could start a forged line, and shortened. */
    private static String printable(String codecName) {
        StringBuilder printable = new StringBuilder(Math.min(codecName.length(), MAX_REPORTED_NAME_LENGTH + 3));
        for (int i = 0; i < codecName.length() && i < MAX_REPORTED_NAME_LENGTH; i++) {
            char c = codecName.charAt(i);
            printable.append(isLineBreaking(c) ? '?' : c);
        }
        if (codecName.length() > MAX_REPORTED_NAME_LENGTH) {
            printable.append("...");
        }
        return printable.toString();
    }

    private static boolean isLineBreaking(char c) {
        int type = Character.getType(c);
        return Character.isISOControl(c) || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }
}
