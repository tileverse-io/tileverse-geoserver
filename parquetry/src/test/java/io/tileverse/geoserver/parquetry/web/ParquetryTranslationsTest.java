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
package io.tileverse.geoserver.parquetry.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.geotools.api.data.DataAccessFactory.Param;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.parquetry.geotools.iceberg.IcebergDataStoreFactory;
import io.tileverse.parquetry.geotools.parquet.GeoParquetDataStoreFactory;
import io.tileverse.parquetry.geotools.parquet.StacDataStoreFactory;

/**
 * Holds the translations of the parquetry labels to the texts they translate: a bundle per language with the keys of
 * the default bundle, a tooltip per store parameter outside the storage section, and no other key. The default bundle
 * has no such tooltips: the page shows the English descriptions of Parquetry. A translation also keeps the placeholders
 * of the default bundle and is written in ASCII, as read by GeoServer.
 */
class ParquetryTranslationsTest {

    private static final String LABELS = "GeoServerApplication%s.properties";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d+\\}");

    static Stream<String> languages() {
        return Stream.of("es", "de", "fr", "it");
    }

    @ParameterizedTest
    @MethodSource("languages")
    void keysAndParameterTooltips(String language) throws IOException {
        Set<String> expected = new TreeSet<>(read(fileOf(null)).stringPropertyNames());
        expected.addAll(parameterTooltipKeys());

        Set<String> translated = new TreeSet<>(read(fileOf(language)).stringPropertyNames());

        assertThat(translated).isEqualTo(expected);
    }

    @ParameterizedTest
    @MethodSource("languages")
    void noTextIsEmpty(String language) throws IOException {
        Properties translated = read(fileOf(language));

        assertThat(translated.values())
                .allSatisfy(text -> assertThat(text.toString()).isNotBlank());
    }

    @ParameterizedTest
    @MethodSource("languages")
    void samePlaceholders(String language) throws IOException {
        Properties english = read(fileOf(null));
        Properties translated = read(fileOf(language));

        for (String key : english.stringPropertyNames()) {
            Set<String> expected = placeholdersOf(english.getProperty(key));
            assertThat(placeholdersOf(translated.getProperty(key))).as(key).isEqualTo(expected);
        }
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
    void writtenInAscii(String language) throws IOException {
        URL file = fileOf(language);
        try (InputStream in = file.openStream()) {
            byte[] bytes = in.readAllBytes();
            for (byte each : bytes) {
                assertThat(each).as("a byte of %s", file).isNotNegative();
            }
        }
    }

    /**
     * The tooltip keys of the parameters shown by the parquetry store pages outside their storage section. The pages
     * show no namespace row.
     */
    private static Set<String> parameterTooltipKeys() {
        Set<String> keys = new TreeSet<>();
        Stream<Param[]> factories = Stream.of(
                new GeoParquetDataStoreFactory().getParametersInfo(),
                new IcebergDataStoreFactory().getParametersInfo(),
                new StacDataStoreFactory().getParametersInfo());
        factories
                .flatMap(Stream::of)
                .map(param -> param.key)
                .filter(key -> !key.startsWith("storage."))
                .filter(key -> !key.equals("namespace"))
                .forEach(key -> keys.add(key + ".tooltip"));
        return keys;
    }

    private static Set<String> placeholdersOf(String text) {
        Set<String> placeholders = new TreeSet<>();
        Matcher matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            placeholders.add(matcher.group());
        }
        return placeholders;
    }

    /**
     * The file of this module among the bundles of that name on the classpath, GeoServer's own and the shared panels'
     * included: the one naming the row groups of a Parquet file. A null language names the default bundle.
     */
    private static URL fileOf(String language) throws IOException {
        String suffix = language == null ? "" : "_" + language;
        String path = LABELS.formatted(suffix);
        ClassLoader classpath = ParquetryTranslationsTest.class.getClassLoader();
        List<URL> candidates = Collections.list(classpath.getResources(path));
        for (URL candidate : candidates) {
            Properties properties = read(candidate);
            if (properties.containsKey("ParquetFileColumns.rowGroups")) {
                return candidate;
            }
        }
        return fail("no bundle %s of this module among %s", path, candidates);
    }

    private static Properties read(URL file) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = file.openStream()) {
            properties.load(in);
        }
        return properties;
    }
}
