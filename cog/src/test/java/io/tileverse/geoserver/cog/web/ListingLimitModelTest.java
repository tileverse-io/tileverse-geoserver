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

import java.io.Serializable;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.apache.wicket.model.IModel;
import org.apache.wicket.model.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The listing limit of a store as edited by its page: a number in the field, text among the parameters. */
class ListingLimitModelTest {

    private final HashMap<String, Serializable> parameters = new HashMap<>();

    private final IModel<Map<String, Serializable>> parametersModel = Model.ofMap(parameters);

    private final ListingLimitModel limit = new ListingLimitModel(parametersModel);

    static Stream<Arguments> storedValues() {
        return Stream.of(
                Arguments.of("20000", 20_000),
                Arguments.of(" 7 ", 7),
                Arguments.of(Integer.valueOf(42), 42),
                Arguments.of("0", 0),
                Arguments.of("-5", -5),
                Arguments.of("", null),
                Arguments.of("many", null),
                Arguments.of("99999999999", null));
    }

    @ParameterizedTest
    @MethodSource("storedValues")
    void readsTheStoredParameterAsANumberOrNothing(Serializable stored, Integer expected) {
        parameters.put("cog.listing.limit", stored);

        assertThat(limit.getObject()).isEqualTo(expected);
    }

    @Test
    void readsNothingWhenTheParameterIsNotSet() {
        assertThat(limit.getObject()).isNull();
    }

    static Stream<String> storedValuesOtherThanAnInt() {
        return Stream.of("many", "99999999999", "${COG_LIMIT", "$COG_LIMIT");
    }

    @ParameterizedTest
    @MethodSource("storedValuesOtherThanAnInt")
    void readingAStoredValueOtherThanAnIntRemovesIt(String stored) {
        parameters.put("cog.listing.limit", stored);

        Integer shown = limit.getObject();

        assertThat(shown).isNull();
        assertThat(parameters).doesNotContainKey("cog.listing.limit");
    }

    static Stream<String> placeholders() {
        return Stream.of("${COG_LIMIT}", " ${cog.limit} ");
    }

    @ParameterizedTest
    @MethodSource("placeholders")
    void aPlaceholderIsKept(String stored) {
        parameters.put("cog.listing.limit", stored);

        Integer shown = limit.getObject();

        assertThat(shown).isNull();
        assertThat(parameters).containsEntry("cog.listing.limit", stored);
    }

    static Stream<Arguments> storedPlaceholders() {
        return Stream.of(Arguments.of("${COG_LIMIT}", "${COG_LIMIT}"), Arguments.of(" ${cog.limit} ", "${cog.limit}"));
    }

    @ParameterizedTest
    @MethodSource("storedPlaceholders")
    void tellsTheEnvironmentPlaceholderOfTheStore(String stored, String expected) {
        parameters.put("cog.listing.limit", stored);

        assertThat(limit.environmentPlaceholder()).contains(expected);
    }

    static Stream<String> storedValuesOtherThanAPlaceholder() {
        return Stream.of("20000", "many", "", "${COG_LIMIT", "$COG_LIMIT");
    }

    @ParameterizedTest
    @MethodSource("storedValuesOtherThanAPlaceholder")
    void tellsNoEnvironmentPlaceholderForAnotherStoredValue(String stored) {
        parameters.put("cog.listing.limit", stored);

        assertThat(limit.environmentPlaceholder()).isEmpty();
    }

    @Test
    void tellsNoEnvironmentPlaceholderWhenTheParameterIsNotSet() {
        assertThat(limit.environmentPlaceholder()).isEmpty();
    }

    static Stream<String> blankValues() {
        return Stream.of("", "   ");
    }

    @ParameterizedTest
    @MethodSource("blankValues")
    void aBlankValueIsKeptNotRemoved(String stored) {
        parameters.put("cog.listing.limit", stored);

        Integer shown = limit.getObject();

        assertThat(shown).isNull();
        assertThat(parameters).containsEntry("cog.listing.limit", stored);
    }

    @Test
    void writesTheLimitAsText() {
        limit.setObject(20_000);

        assertThat(parameters).containsEntry("cog.listing.limit", "20000");
    }

    @Test
    void anEmptiedFieldRemovesTheParameter() {
        parameters.put("cog.listing.limit", "20000");

        limit.setObject(null);

        assertThat(parameters).doesNotContainKey("cog.listing.limit");
    }
}
