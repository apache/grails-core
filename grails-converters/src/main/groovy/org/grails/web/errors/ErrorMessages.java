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
package org.grails.web.errors;

import java.lang.reflect.Method;
import java.util.Locale;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.context.support.AbstractMessageSource;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.context.support.DelegatingMessageSource;
import org.springframework.util.ReflectionUtils;

/**
 * Resolves the message of a validation error, without the cost of a {@link NoSuchMessageException} for
 * each error that has neither a translation nor a default message.
 *
 * <p>A {@link MessageSource} may translate an error by more than its codes, such as by the field of a
 * {@code FieldError}. The original error is therefore always handed to the source, unless the source is known
 * to use Spring's own lookup, which only reads the codes and arguments of an error without a default message.</p>
 *
 * @since 10.0
 */
public final class ErrorMessages {

    /**
     * Both lookup paths use the same internal code and parent lookup. Only the single-code lookup
     * asks for a default after each miss, so a custom fallback can hide a later translation.
     */
    private static final ClassValue<Boolean> INHERITS_SPRING_LOOKUP = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (AbstractMessageSource.class.isAssignableFrom(type)) {
                return isDeclaredBy(AbstractMessageSource.class, type, "getDefaultMessage", MessageSourceResolvable.class, Locale.class) &&
                        isDeclaredBy(AbstractMessageSource.class, type, "getDefaultMessage", String.class);
            }
            return inheritsDelegation(AbstractApplicationContext.class, type) ||
                    inheritsDelegation(DelegatingMessageSource.class, type);
        }
    };

    private ErrorMessages() {
    }

    /**
     * @param messageSource resolves the message
     * @param error the error, whose default message is used when none of its codes has a message
     * @param locale the locale of the message
     * @return the message, or null when the error has neither a message nor a default message, or when an
     * argument of the error cannot be resolved
     */
    public static String resolve(MessageSource messageSource, MessageSourceResolvable error, Locale locale) {
        try {
            if (error.getDefaultMessage() == null && usesSpringLookup(messageSource)) {
                return resolveCodes(messageSource, error.getCodes(), error.getArguments(), locale);
            }
            return messageSource.getMessage(error, locale);
        }
        catch (NoSuchMessageException ignored) {
            // Also thrown for an argument that is itself a MessageSourceResolvable without a message.
            return null;
        }
    }

    private static String resolveCodes(MessageSource messageSource, String[] codes, Object[] arguments, Locale locale) {
        if (codes == null) {
            return null;
        }
        for (String code : codes) {
            String message = messageSource.getMessage(code, arguments, null, locale);
            if (message == null) {
                continue;
            }
            // With useCodeAsDefaultMessage a miss can look like a match. Only the
            // resolvable overload tries all codes before falling back to the first.
            if (codes.length > 1 && message.equals(code)) {
                return messageSource.getMessage(
                        new DefaultMessageSourceResolvable(codes, arguments, codes[0]), locale);
            }
            return message;
        }
        return null;
    }

    private static boolean usesSpringLookup(MessageSource messageSource) {
        MessageSource source = messageSource;
        while (source != null && INHERITS_SPRING_LOOKUP.get(source.getClass())) {
            if (source instanceof AbstractMessageSource) {
                return true;
            }
            // An application context and a delegating source hand the resolvable to another source.
            source = source instanceof DelegatingMessageSource delegating ?
                    delegating.getParentMessageSource() :
                    messageSourceOf((ConfigurableApplicationContext) source);
        }
        return false;
    }

    private static MessageSource messageSourceOf(ConfigurableApplicationContext context) {
        String beanName = AbstractApplicationContext.MESSAGE_SOURCE_BEAN_NAME;
        return context.isActive() && context.containsLocalBean(beanName) ?
                context.getBean(beanName, MessageSource.class) :
                null;
    }

    /**
     * The lookup by code replaces the lookup of the resolvable, so neither may be customized.
     */
    private static boolean inheritsDelegation(Class<?> delegatingType, Class<?> type) {
        return isDeclaredBy(delegatingType, type, "getMessage", MessageSourceResolvable.class, Locale.class) &&
                isDeclaredBy(delegatingType, type, "getMessage", String.class, Object[].class, String.class, Locale.class);
    }

    private static boolean isDeclaredBy(Class<?> declaringType, Class<?> type, String methodName, Class<?>... parameterTypes) {
        Method method = ReflectionUtils.findMethod(type, methodName, parameterTypes);
        return method != null && method.getDeclaringClass() == declaringType;
    }
}
