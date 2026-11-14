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
package io.tileverse.geoserver.cog.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;

import org.junit.jupiter.api.Test;

import io.tileverse.cog.ByteArrayRangeReader;
import io.tileverse.cog.CogImage;
import io.tileverse.cog.CountingRangeReader;
import io.tileverse.cog.Fixtures;

import io.tileverse.geoserver.cog.config.CogCachesConfiguration.CachesReset;

class CogCachesConfigurationTest {

    // A second open of the same object reads its directories again only if the reset emptied the caches.
    @Test
    void resetEmptiesTheCogCaches() throws IOException {
        byte[] file = Files.readAllBytes(Fixtures.path(Fixtures.COG_DEFLATE));
        CountingRangeReader first = new CountingRangeReader(new ByteArrayRangeReader(file));
        CogImage.open(first).close();

        new CachesReset().onReset();

        CountingRangeReader second =
                new CountingRangeReader(new ByteArrayRangeReader(file), first.getSourceIdentifier());
        CogImage.open(second).close();
        assertThat(second.calls()).as("reads of the reopened object").isPositive();
    }
}
