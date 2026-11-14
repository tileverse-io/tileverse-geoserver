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

import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CommunityLocationTest {

    @Test
    void readsSchemeAndHost() {
        CommunityLocation location = CommunityLocation.of("HTTPS://Acc.Blob.Core.Windows.Net/c/a.tif");

        assertThat(location.scheme()).isEqualTo("https");
        assertThat(location.host()).isEqualTo("acc.blob.core.windows.net");
        assertThat(location.isHttp()).isTrue();
    }

    @Test
    void invalidUriKeepsItsQuery() {
        CommunityLocation location = CommunityLocation.of("not a uri?sig=abc");

        assertThat(location.scheme()).isEmpty();
        assertThat(location.host()).isEmpty();
        assertThat(location.query()).isEqualTo("sig=abc");
    }

    @Test
    void readsTheQuery() {
        CommunityLocation location = CommunityLocation.of("https://h/a.tif?sv=2020&SIG=abc&flag");

        assertThat(location.query()).isEqualTo("sv=2020&SIG=abc&flag");
        assertThat(location.parameter("sig")).contains("abc");
        assertThat(location.parameter("flag")).contains("");
        assertThat(location.parameter("other")).isEmpty();
        assertThat(location.parameterValues()).containsExactly("2020", "abc");
        assertThat(location.withoutQuery()).isEqualTo("https://h/a.tif");
    }

    @ParameterizedTest
    @MethodSource("maskedQueries")
    void masksTheQuery(String text, String expected) {
        assertThat(CommunityLocation.of(text).withQueryMasked()).isEqualTo(expected);
    }

    static Stream<Arguments> maskedQueries() {
        return Stream.of(
                Arguments.of("https://h/a.tif?sig=abc", "https://h/a.tif?********"),
                Arguments.of("https://h/a.tif?", "https://h/a.tif?"),
                Arguments.of("https://h/a.tif", "https://h/a.tif"));
    }

    @ParameterizedTest
    @MethodSource("hostRegions")
    void readsTheRegionOfTheHost(String text, Optional<String> expected) {
        assertThat(CommunityLocation.of(text).regionInHost()).isEqualTo(expected);
    }

    static Stream<Arguments> hostRegions() {
        Optional<String> region = Optional.of("eu-west-1");
        return Stream.of(
                Arguments.of("https://b.s3.eu-west-1.amazonaws.com/a.tif", region),
                Arguments.of("https://b.s3-eu-west-1.amazonaws.com/a.tif", region),
                Arguments.of("https://s3.eu-west-1.amazonaws.com/b/a.tif", region),
                Arguments.of("https://s3-eu-west-1.amazonaws.com/b/a.tif", region),
                Arguments.of("https://b.s3.amazonaws.com/a.tif", Optional.empty()),
                Arguments.of("https://s3.amazonaws.com/b/a.tif", Optional.empty()),
                Arguments.of("s3://b.s3.eu-west-1.amazonaws.com/a.tif", Optional.empty()),
                Arguments.of("https://h/a.tif", Optional.empty()));
    }

    @ParameterizedTest
    @MethodSource("azureHosts")
    void readsTheAzureAccount(String text, Optional<String> expected) {
        assertThat(CommunityLocation.of(text).azureAccount()).isEqualTo(expected);
    }

    static Stream<Arguments> azureHosts() {
        return Stream.of(
                Arguments.of("https://Acc.blob.core.windows.net/c/a.tif", Optional.of("Acc")),
                Arguments.of("https://acc.blob.core.windows.net.example.com/c/a.tif", Optional.empty()),
                Arguments.of("http://azurite:10000/devstoreaccount1/c/a.tif", Optional.empty()));
    }

    @Test
    void readsAParameterOfAText() {
        assertThat(CommunityLocation.parameterOf("sv=1&sig=abc", "SIG")).contains("abc");
        assertThat(CommunityLocation.parameterOf("", "sig")).isEmpty();
    }
}
