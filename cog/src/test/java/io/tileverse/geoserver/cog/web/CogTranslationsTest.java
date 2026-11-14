/*
 * (c) Copyright 2026 Multiversio LLC. All rights reserved.
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 2 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */
package io.tileverse.geoserver.cog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Holds the translations of the COG store page to the texts they translate: a bundle per language with the keys of the
 * default bundle and no other, written in ASCII as read by GeoServer.
 */
class CogTranslationsTest {

    private static final String LABELS = "GeoServerApplication%s.properties";

    static Stream<String> languages() {
        return Stream.of("es", "de", "fr", "it");
    }

    @ParameterizedTest
    @MethodSource("languages")
    void aTranslationHasTheKeysOfTheDefaultBundleAndNoOther(String language) throws IOException {
        Set<String> translated = keysOf(language);

        assertThat(translated).isEqualTo(keysOf(null));
    }

    @ParameterizedTest
    @MethodSource("languages")
    void aTranslationLeavesNoTextEmpty(String language) throws IOException {
        Properties translated = read(fileOf(language));

        assertThat(translated.values())
                .allSatisfy(text -> assertThat(text.toString()).isNotBlank());
    }

    // Wicket doubles each apostrophe before it formats a message: a doubled one in the file shows twice on the page
    @ParameterizedTest
    @MethodSource("languages")
    void noDoubledApostrophes(String language) throws IOException {
        Properties translated = read(fileOf(language));

        assertThat(translated.values())
                .allSatisfy(text -> assertThat(text.toString()).doesNotContain("''"));
    }

    /** GeoServer reads a bundle as ISO-8859-1: a file saved as UTF-8 would show garbled accents. */
    @ParameterizedTest
    @MethodSource("languages")
    void aTranslationIsWrittenInAsciiWithUnicodeEscapes(String language) throws IOException {
        URL file = fileOf(language);
        try (InputStream in = file.openStream()) {
            byte[] bytes = in.readAllBytes();
            for (byte each : bytes) {
                assertThat(each).as("a byte of %s", file).isNotNegative();
            }
        }
    }

    private static Set<String> keysOf(String language) throws IOException {
        Properties properties = read(fileOf(language));
        return properties.stringPropertyNames();
    }

    /**
     * The file of this module among the bundles of that name on the classpath, GeoServer's own and the shared panels'
     * included: the one naming the listing limit. A null language names the default bundle.
     */
    static URL fileOf(String language) throws IOException {
        String suffix = language == null ? "" : "_" + language;
        String path = LABELS.formatted(suffix);
        ClassLoader classpath = CogTranslationsTest.class.getClassLoader();
        List<URL> candidates = Collections.list(classpath.getResources(path));
        for (URL candidate : candidates) {
            Properties properties = read(candidate);
            if (properties.containsKey("CogCoverageStoreEditPanel.listingLimit")) {
                return candidate;
            }
        }
        return fail("no bundle %s of this module among %s", path, candidates);
    }

    static Properties read(URL file) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = file.openStream()) {
            properties.load(in);
        }
        return properties;
    }
}
