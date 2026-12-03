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
package io.tileverse.geoserver.cog.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RangeReaderKindTest {

    @ParameterizedTest
    @MethodSource("locations")
    void infersFromTheLocation(String location, RangeReaderKind expected) {
        assertThat(RangeReaderKind.inferredFrom(location)).isEqualTo(expected);
    }

    static Stream<Arguments> locations() {
        return Stream.of(
                Arguments.of("s3://b/k", RangeReaderKind.S3),
                Arguments.of("gs://b/k", RangeReaderKind.GS),
                Arguments.of("https://storage.googleapis.com/b/k", RangeReaderKind.GS),
                Arguments.of("https://storage.cloud.google.com/b/k", RangeReaderKind.GS),
                Arguments.of("https://acc.blob.core.windows.net/c/k", RangeReaderKind.AZURE),
                Arguments.of("https://acc.blob.core.windows.net.example.com/c/k", RangeReaderKind.HTTP),
                Arguments.of("https://h/k", RangeReaderKind.HTTP),
                Arguments.of("https://b.s3.amazonaws.com/k", RangeReaderKind.HTTP),
                Arguments.of("not a location", RangeReaderKind.HTTP));
    }

    @Test
    void communityNamesRoundTrip() {
        for (RangeReaderKind kind : RangeReaderKind.values()) {
            assertThat(RangeReaderKind.ofCommunityName(kind.communityName())).contains(kind);
        }
        assertThat(RangeReaderKind.ofCommunityName("AZURE")).isEmpty();
        assertThat(RangeReaderKind.ofCommunityName(null)).isEmpty();
    }
}
