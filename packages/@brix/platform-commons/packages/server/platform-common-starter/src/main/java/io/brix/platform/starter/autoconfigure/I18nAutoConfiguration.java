/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.starter.autoconfigure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.util.ArrayList;
import java.util.List;

/**
 * Auto-configuration for Brix platform internationalization (i18n) support.
 *
 * <h2>Overview</h2>
 * <p>Assembles a {@link ResourceBundleMessageSource} from the host's settings:</p>
 * <ol>
 *   <li><strong>Base names</strong> from {@link I18nProperties#getBaseNames()}</li>
 *   <li><strong>Additional base names</strong> from {@link I18nProperties#getAdditionalBaseNames()}</li>
 * </ol>
 *
 * <h2>Resolution Order</h2>
 * <p>Spring's {@link ResourceBundleMessageSource} resolves keys from the first bundle
 * that contains a match: {@code brix.i18n.base-names} first, then {@code brix.i18n.additional-base-names}.</p>
 *
 * <h2>Locale Resolution</h2>
 * <p>Registers an {@link AcceptHeaderLocaleResolver} that reads the {@code Accept-Language}
 * HTTP header. The default locale falls back to {@link I18nProperties#getDefaultLocale()}.</p>
 *
 * <h2>Activation</h2>
 * <ul>
 *   <li>Enabled by default. Set {@code brix.i18n.enabled=false} to disable.</li>
 *   <li>Web hosts only.</li>
 *   <li>Backs off if a custom {@link MessageSource} bean is already defined.</li>
 * </ul>
 *
 * @author Brix Platform Team
 * @version 3.1.0
 * @since 3.1.0
 * @see I18nProperties
 * @see ResourceBundleMessageSource
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(
        prefix = "brix.i18n",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
@EnableConfigurationProperties(I18nProperties.class)
public class I18nAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(I18nAutoConfiguration.class);

    /**
     * Creates the {@link MessageSource} over the bundles the host's settings name.
     *
     * @param properties i18n configuration properties
     * @return a fully-configured {@link ResourceBundleMessageSource}
     */
    @Bean
    @ConditionalOnMissingBean
    public MessageSource messageSource(I18nProperties properties) {

        List<String> allBaseNames = new ArrayList<>(properties.getBaseNames());
        allBaseNames.addAll(properties.getAdditionalBaseNames());

        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasenames(allBaseNames.toArray(String[]::new));
        messageSource.setDefaultEncoding(properties.getEncoding().name());
        messageSource.setUseCodeAsDefaultMessage(properties.isUseCodeAsDefaultMessage());
        messageSource.setCacheSeconds(properties.getCacheSeconds());
        messageSource.setDefaultLocale(properties.getDefaultLocale());
        // Fall through to parent if key is not found in any bundle
        messageSource.setFallbackToSystemLocale(false);

        log.info("[I18nAutoConfiguration] Registered {} i18n base names: {}",
                allBaseNames.size(), allBaseNames);

        return messageSource;
    }

    /**
     * Registers a {@link LocaleResolver} that reads the {@code Accept-Language}
     * HTTP header to determine the client locale. Falls back to
     * {@link I18nProperties#getDefaultLocale()} when the header is absent.
     *
     * <p>Backs off if a custom {@link LocaleResolver} is already defined
     * (e.g., session-based or cookie-based resolver).</p>
     *
     * @param properties i18n configuration properties
     * @return an {@link AcceptHeaderLocaleResolver} configured with the default locale
     */
    @Bean
    @ConditionalOnMissingBean
    public LocaleResolver localeResolver(I18nProperties properties) {
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver();
        resolver.setDefaultLocale(properties.getDefaultLocale());
        log.info("[I18nAutoConfiguration] Locale resolver configured with default locale: {}",
                properties.getDefaultLocale());
        return resolver;
    }
}
