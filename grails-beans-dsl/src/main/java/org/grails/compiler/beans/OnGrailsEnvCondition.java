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
package org.grails.compiler.beans;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.ClassUtils;

/**
 * Matches when the current Grails environment satisfies {@code grails.compiler.beans.ConditionalOnGrailsEnv}
 * (matching {@code value} when specified and not excluded by {@code exclude}).
 *
 * <p>Extends {@link SpringBootCondition} so both plugin discovery and Spring Boot's
 * {@code ConditionEvaluationReport} receive clear diagnostic messages.</p>
 */
public class OnGrailsEnvCondition extends SpringBootCondition {

    private static final String ENVIRONMENT_CLASS = "grails.util.Environment";
    private static final String ENVIRONMENT_PROPERTY = "grails.env";
    private static final String ANNOTATION_NAME = "grails.compiler.beans.ConditionalOnGrailsEnv";

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        ConditionMessage.Builder message = ConditionMessage.forCondition("@ConditionalOnGrailsEnv");
        Map<String, Object> attributes = metadata.getAnnotationAttributes(ANNOTATION_NAME);
        if (attributes == null) {
            return ConditionOutcome.noMatch(message.because("no @ConditionalOnGrailsEnv attributes present"));
        }
        String[] includes = attributes.get("value") instanceof String[] arr ? arr : new String[0];
        String[] excludes = attributes.get("exclude") instanceof String[] arr ? arr : new String[0];
        String current = currentEnvironmentName(context);
        if (current == null) {
            return ConditionOutcome.noMatch(message.because("current Grails environment could not be determined"));
        }
        String normalizedCurrent = normalizeEnvironmentName(current);
        for (String excluded : excludes) {
            if (normalizedCurrent.equalsIgnoreCase(normalizeEnvironmentName(excluded))) {
                return ConditionOutcome.noMatch(message.because(
                        "Grails environment [" + normalizedCurrent + "] is excluded by " + Arrays.toString(excludes)));
            }
        }
        if (includes.length > 0) {
            for (String included : includes) {
                if (normalizedCurrent.equalsIgnoreCase(normalizeEnvironmentName(included))) {
                    return ConditionOutcome.match(message.because(
                            "Grails environment [" + normalizedCurrent + "] matched " + Arrays.toString(includes)));
                }
            }
            return ConditionOutcome.noMatch(message.because(
                    "Grails environment [" + normalizedCurrent + "] did not match " + Arrays.toString(includes)));
        }
        return ConditionOutcome.match(message.because("Grails environment [" + normalizedCurrent + "] is allowed"));
    }

    static String normalizeEnvironmentName(String name) {
        if (name == null) {
            return "";
        }
        String lower = name.trim().toLowerCase(Locale.ENGLISH);
        return switch (lower) {
            case "dev" -> "development";
            case "prod" -> "production";
            default -> lower;
        };
    }

    private String currentEnvironmentName(ConditionContext context) {
        String fromGrails = currentEnvironmentNameFromGrails(context.getClassLoader());
        if (fromGrails != null) {
            return fromGrails;
        }
        return context.getEnvironment().getProperty(ENVIRONMENT_PROPERTY);
    }

    private String currentEnvironmentNameFromGrails(ClassLoader classLoader) {
        try {
            ClassLoader loader = classLoader != null ? classLoader : ClassUtils.getDefaultClassLoader();
            Class<?> environmentClass = Class.forName(ENVIRONMENT_CLASS, true, loader);
            Object current = environmentClass.getMethod("getCurrent").invoke(null);
            if (current == null) {
                return null;
            }
            Method getName = environmentClass.getMethod("getName");
            Object name = getName.invoke(current);
            return name == null ? null : name.toString().toLowerCase(Locale.ENGLISH);
        }
        catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
