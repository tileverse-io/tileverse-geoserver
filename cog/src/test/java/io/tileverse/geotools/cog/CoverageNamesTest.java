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
package io.tileverse.geotools.cog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.List;
import java.util.SortedMap;
import java.util.stream.Stream;

import org.geotools.api.data.DataSourceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.storage.RangeReader;

import io.tileverse.cog.collection.CogCollection;

/** Holds the naming of listed objects: key relative to the container, TIFF extension dropped, slashes to dots. */
class CoverageNamesTest {

    private static final URI CONTAINER = URI.create("s3://bucket/prefix/");

    static Stream<Arguments> namedKeys() {
        return Stream.of(
                Arguments.of("scene.tif", "scene"),
                Arguments.of("scene.TIF", "scene"),
                Arguments.of("scene.tiff", "scene"),
                Arguments.of("2024/scene.tif", "2024.scene"),
                Arguments.of("a/b/c.tif", "a.b.c"),
                Arguments.of("my scene.tif", "my scene"),
                Arguments.of("scene.v2.tif", "scene.v2"),
                Arguments.of("report/json.tif", "report.json"));
    }

    @ParameterizedTest
    @MethodSource("namedKeys")
    void nameIsKeyWithDotsForSlashes(String key, String name) {
        assertThat(CoverageNames.nameOfKey(key)).contains(name);
    }

    @ParameterizedTest
    @MethodSource("namedKeys")
    void objectsAreNamedByTheirKeys(String key, String name) throws DataSourceException {
        List<CogCollection.Item> objects = List.of(object(key));

        SortedMap<String, CogCollection.Item> byName = CoverageNames.byName(objects, CONTAINER);

        assertThat(byName.keySet()).containsExactly(name);
    }

    @Test
    void namesAreOrderedAndKeepCaseApart() throws DataSourceException {
        List<CogCollection.Item> objects = List.of(object("b.tif"), object("A.tif"), object("a.tif"));

        SortedMap<String, CogCollection.Item> byName = CoverageNames.byName(objects, CONTAINER);

        assertThat(byName.keySet()).containsExactly("A", "a", "b");
        assertThat(byName.get("b").id()).isEqualTo("b.tif");
    }

    static Stream<Arguments> collidingKeys() {
        return Stream.of(Arguments.of("a/b.tif", "a.b.tif", "a.b"), Arguments.of("x.tif", "x.tiff", "x"));
    }

    @ParameterizedTest
    @MethodSource("collidingKeys")
    void twoKeysOfOneNameAreRejected(String first, String second, String name) {
        List<CogCollection.Item> objects = List.of(object(first), object(second));

        assertThatThrownBy(() -> CoverageNames.byName(objects, CONTAINER))
                .isInstanceOf(DataSourceException.class)
                .hasMessage(first + " and " + second + " under " + CONTAINER + " both map to the coverage name " + name
                        + "; rename one or narrow the store URL");
    }

    @Test
    void aKeyWithoutATiffExtensionHasNoName() {
        assertThat(CoverageNames.nameOfKey("notes.txt")).isEmpty();
    }

    @Test
    void aLookupTriesTheFourCommonSpellingsOfTheExtension() {
        assertThat(CoverageNames.LOOKUP_EXTENSIONS).containsExactly(".tif", ".tiff", ".TIF", ".TIFF");
    }

    /** An object of the listed container, never opened. */
    private static CogCollection.Item object(String key) {
        return new CogCollection.Item() {
            @Override
            public String id() {
                return key;
            }

            @Override
            public String uri() {
                return CONTAINER + key;
            }

            @Override
            public RangeReader open() {
                throw new UnsupportedOperationException("naming opens no object");
            }
        };
    }
}
