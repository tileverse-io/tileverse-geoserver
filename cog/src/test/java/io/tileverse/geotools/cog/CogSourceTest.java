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

import java.util.OptionalInt;
import java.util.Properties;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CogSourceTest {

    static Stream<Arguments> locationsAndCoverageNames() {
        return Stream.of(
                Arguments.of("/data/rasters/orthophoto.tif", "orthophoto"),
                Arguments.of("file:///data/rasters/orthophoto.tif", "orthophoto"),
                Arguments.of("s3://imagery/2026/scene.tiff", "scene"),
                Arguments.of("https://example.org/imagery/scene.tif?X-Amz-Signature=deadbeef", "scene"),
                Arguments.of("https://example.org/imagery/scene.tif#page=1", "scene"),
                // a ? after a # belongs to the fragment, and a dot there is no extension
                Arguments.of("https://example.org/imagery/scene.tif#t=1.5?x=1", "scene"),
                Arguments.of("s3://imagery/no-extension", "no-extension"),
                Arguments.of("orthophoto.tif", "orthophoto"),
                // a bare path keeps ? and # as file name characters, as CogLocation reads it
                Arguments.of("/data/my dir#1%/scene.tif", "scene"),
                Arguments.of("/data/#archive/scene.tif", "scene"),
                Arguments.of("/data/a?b/scene.tif", "scene"),
                Arguments.of("/data/rasters/scene?.tif", "scene?"),
                Arguments.of("C:\\data\\rasters\\orthophoto.tif", "orthophoto"));
    }

    @ParameterizedTest
    @MethodSource("locationsAndCoverageNames")
    void coverageNameIsTheObjectNameAlone(String uri, String expectedName) {
        CogSource source = new CogSource(uri, new Properties());

        assertThat(source.coverageName()).isEqualTo(expectedName);
    }

    @Test
    void storageParamsAreCopiedSoLaterEditsCannotReachTheSource() {
        Properties params = new Properties();
        params.setProperty("storage.s3.region", "eu-central-1");
        CogSource source = new CogSource("s3://imagery/scene.tif", params);

        params.setProperty("storage.s3.region", "us-east-1");

        assertThat(source.storageParams()).containsEntry("storage.s3.region", "eu-central-1");
    }

    @Test
    void toStringNamesTheStorageParametersWithoutTheirValues() {
        Properties params = new Properties();
        params.setProperty("storage.s3.region", "eu-central-1");
        params.setProperty("storage.s3.secret-key", "hunter2");
        CogSource source = new CogSource("s3://imagery/scene.tif", params);

        String printed = source.toString();

        assertThat(printed)
                .contains("s3://imagery/scene.tif")
                .contains("storage.s3.secret-key")
                .doesNotContain("hunter2")
                .doesNotContain("eu-central-1");
    }

    @Test
    void cachesByteRangesUnlessTheStoreTurnsItOff() {
        Properties off = new Properties();
        off.setProperty("storage.caching.enabled", "false");

        CogSource byDefault = new CogSource("s3://imagery/scene.tif", new Properties());
        CogSource turnedOff = new CogSource("s3://imagery/scene.tif", off);

        assertThat(byDefault.storageParams()).containsEntry("storage.caching.enabled", "true");
        assertThat(turnedOff.storageParams()).containsEntry("storage.caching.enabled", "false");
    }

    @Test
    void rejectsAMissingLocationOrParameters() {
        assertThatThrownBy(() -> new CogSource(null, new Properties())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CogSource("s3://imagery/scene.tif", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void aSourceHasNoLimitOfItsOwnUnlessGivenOne() {
        assertThat(new CogSource("s3://bucket/rasters/", new Properties()).listingLimit())
                .isEmpty();
        assertThat(new CogSource("s3://bucket/rasters/", new Properties(), OptionalInt.of(500)).listingLimit())
                .hasValue(500);
    }

    @Test
    void theLimitOfASourceIsAboveZero() {
        Properties none = new Properties();

        assertThatThrownBy(() -> new CogSource("s3://bucket/rasters/", none, OptionalInt.of(0)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("listingLimit must be above zero: 0");
        assertThatThrownBy(() -> new CogSource("s3://bucket/rasters/", none, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("listingLimit cannot be null");
    }
}
