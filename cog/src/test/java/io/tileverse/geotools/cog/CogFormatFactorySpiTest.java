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

import org.geotools.api.coverage.grid.Format;
import org.geotools.coverage.grid.io.GridFormatFinder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.SetSystemProperty;

class CogFormatFactorySpiTest {

    @Test
    void availableByDefault() {
        assertThat(new CogFormatFactorySpi().isAvailable()).isTrue();
    }

    @Test
    @SetSystemProperty(key = "tileverse.geotools.cog.disabled", value = "true")
    void systemPropertyDisablesTheFactory() {
        assertThat(new CogFormatFactorySpi().isAvailable()).isFalse();
    }

    @Test
    @SetSystemProperty(key = "tileverse.geotools.cog.disabled", value = "false")
    void systemPropertySetToFalseLeavesTheFactoryAvailable() {
        assertThat(new CogFormatFactorySpi().isAvailable()).isTrue();
    }

    @Test
    @SetSystemProperty(key = "tileverse.geotools.cog.disabled", value = "true")
    void disabledFactoryRefusesToCreateTheFormatAndSaysWhy() {
        CogFormatFactorySpi factory = new CogFormatFactorySpi();

        assertThatThrownBy(factory::createFormat)
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("tileverse.geotools.cog.disabled");
    }

    @Test
    @SetSystemProperty(key = "tileverse.geotools.cog.disabled", value = "true")
    void gridFormatFinderLeavesADisabledFormatOut() {
        Format[] formats = GridFormatFinder.getFormatArray();

        assertThat(formats).extracting(Format::getName).doesNotContain("COG");
    }
}
