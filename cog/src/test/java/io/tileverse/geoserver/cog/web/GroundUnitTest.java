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
import static org.assertj.core.api.Assertions.within;

import java.util.stream.Stream;

import org.geotools.measure.Units;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The units of the pixel sizes of a file, looked up from the EPSG code of its CRS. */
class GroundUnitTest {

    @ParameterizedTest
    @MethodSource("units")
    void findsTheUnitOfACode(int code, String symbol, double meters) {
        GroundUnit unit = GroundUnit.ofEpsg(code).orElseThrow();

        assertThat(unit.symbol()).isEqualTo(symbol);
        assertThat(unit.meters()).isCloseTo(meters, within(1e-9));
    }

    static Stream<Arguments> units() {
        double degree = 6378137.0 * 2.0 * Math.PI / 360;
        return Stream.of(
                Arguments.of(32633, "m", 1.0),
                Arguments.of(3857, "m", 1.0),
                Arguments.of(2222, "ft", 0.3048),
                Arguments.of(2263, "ftUS", 1200.0 / 3937.0),
                Arguments.of(4326, "\u00b0", degree),
                // a grad is 0.9 degrees
                Arguments.of(4807, "grad", 0.9 * degree));
    }

    @Test
    void anUnknownCodeHasNoUnit() {
        assertThat(GroundUnit.ofEpsg(1)).isEmpty();
    }

    @Test
    void aTimeIsNoGroundUnit() {
        assertThat(GroundUnit.of(Units.YEAR)).isEmpty();
    }

    @Test
    void theDegreeSignTouchesTheNumber() {
        assertThat(new GroundUnit("\u00b0", 1).suffix()).isEqualTo("\u00b0");
        assertThat(new GroundUnit("m", 1).suffix()).isEqualTo(" m");
    }
}
