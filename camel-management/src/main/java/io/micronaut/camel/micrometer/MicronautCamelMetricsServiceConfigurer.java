/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.camel.micrometer;

import io.micronaut.core.annotation.Internal;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.ExtendedPropertyConfigurerGetter;
import org.apache.camel.spi.GeneratedPropertyConfigurer;
import org.apache.camel.support.component.PropertyConfigurerSupport;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Binds the {@code camel.metrics.*} options to {@link MicronautCamelMetricsService} without reflection, so
 * that the options also apply in a native image. Camel Main finds it through the
 * {@code META-INF/services/org/apache/camel/configurer} service file named after the service class, as it
 * finds the configurers that Camel generates for its own classes.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class MicronautCamelMetricsServiceConfigurer extends PropertyConfigurerSupport
    implements GeneratedPropertyConfigurer, ExtendedPropertyConfigurerGetter {

    private static final Map<String, Class<?>> OPTIONS = options();

    private static Map<String, Class<?>> options() {
        Map<String, Class<?>> options = new LinkedHashMap<>();
        options.put("BaseEndpointURIExchangeEventNotifier", boolean.class);
        options.put("Binders", String.class);
        options.put("ClearOnReload", boolean.class);
        options.put("EnableExchangeEventNotifier", boolean.class);
        options.put("EnableInstrumentedThreadPoolFactory", boolean.class);
        options.put("EnableMessageHistory", boolean.class);
        options.put("EnableRouteEventNotifier", boolean.class);
        options.put("EnableRoutePolicy", boolean.class);
        options.put("LogMetricsOnShutdown", boolean.class);
        options.put("LogMetricsOnShutdownFilters", String.class);
        options.put("NamingStrategy", String.class);
        options.put("Path", String.class);
        options.put("RoutePolicyLevel", String.class);
        options.put("SkipCamelInfo", boolean.class);
        options.put("TextFormatVersion", String.class);
        return Map.copyOf(options);
    }

    @Override
    public boolean configure(CamelContext camelContext, Object obj, String name, Object value, boolean ignoreCase) {
        MicronautCamelMetricsService target = (MicronautCamelMetricsService) obj;
        switch (key(name, ignoreCase)) {
            case "baseendpointuriexchangeeventnotifier" ->
                target.setBaseEndpointURIExchangeEventNotifier(property(camelContext, boolean.class, value));
            case "binders" -> target.setBinders(property(camelContext, String.class, value));
            case "clearonreload" -> target.setClearOnReload(property(camelContext, boolean.class, value));
            case "enableexchangeeventnotifier" ->
                target.setEnableExchangeEventNotifier(property(camelContext, boolean.class, value));
            case "enableinstrumentedthreadpoolfactory" ->
                target.setEnableInstrumentedThreadPoolFactory(property(camelContext, boolean.class, value));
            case "enablemessagehistory" -> target.setEnableMessageHistory(property(camelContext, boolean.class, value));
            case "enablerouteeventnotifier" ->
                target.setEnableRouteEventNotifier(property(camelContext, boolean.class, value));
            case "enableroutepolicy" -> target.setEnableRoutePolicy(property(camelContext, boolean.class, value));
            case "logmetricsonshutdown" -> target.setLogMetricsOnShutdown(property(camelContext, boolean.class, value));
            case "logmetricsonshutdownfilters" ->
                target.setLogMetricsOnShutdownFilters(property(camelContext, String.class, value));
            case "namingstrategy" -> target.setNamingStrategy(property(camelContext, String.class, value));
            case "path" -> target.setPath(property(camelContext, String.class, value));
            case "routepolicylevel" -> target.setRoutePolicyLevel(property(camelContext, String.class, value));
            case "skipcamelinfo" -> target.setSkipCamelInfo(property(camelContext, boolean.class, value));
            case "textformatversion" -> target.setTextFormatVersion(property(camelContext, String.class, value));
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public Map<String, Object> getAllOptions(Object target) {
        return Map.copyOf(OPTIONS);
    }

    @Override
    public @Nullable Class<?> getOptionType(String name, boolean ignoreCase) {
        String key = key(name, ignoreCase);
        return OPTIONS.entrySet().stream()
            .filter(option -> key(option.getKey(), true).equals(key))
            .map(Map.Entry::getValue)
            .findFirst()
            .orElse(null);
    }

    @Override
    public @Nullable Object getOptionValue(Object obj, String name, boolean ignoreCase) {
        MicronautCamelMetricsService target = (MicronautCamelMetricsService) obj;
        return switch (key(name, ignoreCase)) {
            case "baseendpointuriexchangeeventnotifier" -> target.isBaseEndpointURIExchangeEventNotifier();
            case "binders" -> target.getBinders();
            case "clearonreload" -> target.isClearOnReload();
            case "enableexchangeeventnotifier" -> target.isEnableExchangeEventNotifier();
            case "enableinstrumentedthreadpoolfactory" -> target.isEnableInstrumentedThreadPoolFactory();
            case "enablemessagehistory" -> target.isEnableMessageHistory();
            case "enablerouteeventnotifier" -> target.isEnableRouteEventNotifier();
            case "enableroutepolicy" -> target.isEnableRoutePolicy();
            case "logmetricsonshutdown" -> target.isLogMetricsOnShutdown();
            case "logmetricsonshutdownfilters" -> target.getLogMetricsOnShutdownFilters();
            case "namingstrategy" -> target.getNamingStrategy();
            case "path" -> target.getPath();
            case "routepolicylevel" -> target.getRoutePolicyLevel();
            case "skipcamelinfo" -> target.isSkipCamelInfo();
            case "textformatversion" -> target.getTextFormatVersion();
            default -> null;
        };
    }

    /**
     * @return The key of an option name: ignoring the case, the name without its dashes, as Camel Main passes the
     * names either in camel case or in the kebab case of the configuration; otherwise only the exact name of an
     * option, in camel case or as {@link #getAllOptions(Object)} lists it, has a key, and another name has none
     */
    private static String key(String name, boolean ignoreCase) {
        if (ignoreCase) {
            return name.replace("-", "").toLowerCase(Locale.ROOT);
        }
        for (String option : OPTIONS.keySet()) {
            if (option.equals(name) || decapitalize(option).equals(name)) {
                return option.toLowerCase(Locale.ROOT);
            }
        }
        return "";
    }

    private static String decapitalize(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
