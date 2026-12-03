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

import java.util.Map;
import java.util.OptionalInt;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Holds the resolution order of the listing limit of a store, and the effect of a bad store or deployment value. */
class CogListingLimitTest {

    private static final UnaryOperator<String> NOTHING_SET = name -> null;

    private static final Logger LIMIT_LOGGER = Logger.getLogger(CogListingLimit.class.getName());

    private Level levelBeforeTheTest;

    /** Bad deployment values are warned about by design: the warnings stay out of the build output. */
    @BeforeEach
    void silenceTheExpectedWarnings() {
        levelBeforeTheTest = LIMIT_LOGGER.getLevel();
        LIMIT_LOGGER.setLevel(Level.OFF);
    }

    @AfterEach
    void restoreTheLogLevel() {
        LIMIT_LOGGER.setLevel(levelBeforeTheTest);
    }

    @Test
    void theDefaultIsTenThousand() {
        assertThat(CogListingLimit.of(OptionalInt.empty(), NOTHING_SET, NOTHING_SET))
                .isEqualTo(10_000);
    }

    @Test
    void theStoreLimitWinsOverTheDeployment() {
        UnaryOperator<String> properties = Map.of(CogListingLimit.SYSTEM_PROPERTY, "300")::get;
        UnaryOperator<String> environment = Map.of(CogListingLimit.ENVIRONMENT_VARIABLE, "200")::get;

        assertThat(CogListingLimit.of(OptionalInt.of(50), properties, environment))
                .isEqualTo(50);
    }

    @Test
    void theSystemPropertyWinsOverTheEnvironmentVariable() {
        UnaryOperator<String> properties = Map.of(CogListingLimit.SYSTEM_PROPERTY, "300")::get;
        UnaryOperator<String> environment = Map.of(CogListingLimit.ENVIRONMENT_VARIABLE, "200")::get;

        assertThat(CogListingLimit.of(OptionalInt.empty(), properties, environment))
                .isEqualTo(300);
    }

    @Test
    void theEnvironmentVariableWinsOverTheDefault() {
        UnaryOperator<String> environment = Map.of(CogListingLimit.ENVIRONMENT_VARIABLE, " 200 ")::get;

        assertThat(CogListingLimit.of(OptionalInt.empty(), NOTHING_SET, environment))
                .isEqualTo(200);
    }

    static Stream<String> badValues() {
        return Stream.of("abc", "0", "-5", "1.5", "99999999999");
    }

    @ParameterizedTest
    @MethodSource("badValues")
    void aBadDeploymentValueIsSkipped(String bad) {
        UnaryOperator<String> badProperty = Map.of(CogListingLimit.SYSTEM_PROPERTY, bad)::get;
        UnaryOperator<String> goodEnvironment = Map.of(CogListingLimit.ENVIRONMENT_VARIABLE, "200")::get;
        UnaryOperator<String> badEnvironment = Map.of(CogListingLimit.ENVIRONMENT_VARIABLE, bad)::get;

        assertThat(CogListingLimit.of(OptionalInt.empty(), badProperty, goodEnvironment))
                .isEqualTo(200);
        assertThat(CogListingLimit.of(OptionalInt.empty(), NOTHING_SET, badEnvironment))
                .isEqualTo(10_000);
    }

    static Stream<Arguments> storeParameters() {
        return Stream.of(
                Arguments.of("20000", OptionalInt.of(20_000)),
                Arguments.of(" 7 ", OptionalInt.of(7)),
                Arguments.of(Integer.valueOf(42), OptionalInt.of(42)),
                Arguments.of("", OptionalInt.empty()),
                Arguments.of("   ", OptionalInt.empty()),
                Arguments.of(null, OptionalInt.empty()));
    }

    @ParameterizedTest
    @MethodSource("storeParameters")
    void aStoreParameterParsesAndABlankOneIsNotSet(Object value, OptionalInt expected) {
        assertThat(CogListingLimit.parseStoreParameter(value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @MethodSource("badValues")
    void aBadStoreParameterIsRejectedNamingItself(String bad) {
        assertThatThrownBy(() -> CogListingLimit.parseStoreParameter(bad))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cog.listing.limit must be a whole number above zero, not \"" + bad + "\"");
    }

    @Test
    void theNamesFollowTileverse() {
        assertThat(CogListingLimit.STORE_PARAMETER).isEqualTo("cog.listing.limit");
        assertThat(CogListingLimit.SYSTEM_PROPERTY).isEqualTo("io.tileverse.cog.listing.limit");
        assertThat(CogListingLimit.ENVIRONMENT_VARIABLE).isEqualTo("IO_TILEVERSE_COG_LISTING_LIMIT");
    }
}
