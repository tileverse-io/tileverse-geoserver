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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import org.geoserver.catalog.CoverageDimensionInfo;
import org.geoserver.catalog.ResourceInfo;
import org.geoserver.catalog.impl.CoverageDimensionImpl;
import org.geoserver.catalog.impl.CoverageInfoImpl;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.geometry.GeneralBounds;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.tileverse.cog.Fixtures;

import io.tileverse.geotools.cog.CogGridCoverage2DReader;
import io.tileverse.geotools.cog.CogSource;

import io.tileverse.geoserver.web.storage.migration.CheckResult;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

class CogVerificationTest {

    /** The URL of the sample file. */
    private static String sampleUrl;

    /** The bounds of the sample file, read by the reader of the plugin. */
    private static GeneralBounds sampleBounds;

    /** The number of bands of the sample file. */
    private static int sampleBands;

    private final CogVerification verification = new CogVerification();

    @BeforeAll
    static void readTheSample() throws IOException {
        Path sample = Fixtures.path(Fixtures.COG_DEFLATE);
        sampleUrl = sample.toUri().toString();
        CogSource source = new CogSource(sampleUrl, new Properties());
        CogGridCoverage2DReader reader = new CogGridCoverage2DReader(source);
        try {
            sampleBounds = reader.getOriginalEnvelope();
            sampleBands = reader.getImageLayout().getSampleModel(null).getNumBands();
        } finally {
            reader.dispose();
        }
    }

    @Test
    void movedBoundsAreADifference() {
        GeneralBounds moved = new GeneralBounds(sampleBounds);
        double span = moved.getSpan(0);
        moved.setRange(0, moved.getMinimum(0) + span, moved.getMaximum(0) + span);
        CoverageInfoImpl coverage = coverage();
        coverage.setNativeBoundingBox(ReferencedEnvelope.reference(moved));

        CheckResult result = verify(coverage);

        MigrationNote expected = MigrationNote.difference("CogMigration.boundsDiffer");
        assertThat(result.layers().get(0).notes()).containsExactly(expected);
    }

    @Test
    void otherBandCountIsADifference() {
        CoverageInfoImpl coverage = coverage();
        List<CoverageDimensionInfo> dimensions = coverage.getDimensions();
        for (int band = 0; band <= sampleBands; band++) {
            dimensions.add(new CoverageDimensionImpl());
        }
        String saved = String.valueOf(sampleBands + 1);
        String found = String.valueOf(sampleBands);

        CheckResult result = verify(coverage);

        MigrationNote expected = MigrationNote.difference("CogMigration.bandsDiffer", saved, found);
        assertThat(result.layers().get(0).notes()).containsExactly(expected);
    }

    // The store opens: a failing comparison is not a store that cannot be opened
    @Test
    void comparisonFailurePropagates() {
        CoverageInfoImpl coverage = new FailingCoverage();
        coverage.setId("failing");

        assertThatThrownBy(() -> verify(coverage)).isInstanceOf(IllegalStateException.class);
    }

    private CheckResult verify(CoverageInfoImpl coverage) {
        MigrationPlan plan = MigrationPlan.to("COG").url(sampleUrl).build();
        List<ResourceInfo> resources = List.of(coverage);
        return verification.verify(resources, plan);
    }

    /** A coverage without CRS, bounds or dimensions: nothing is compared until a test sets one. */
    private static CoverageInfoImpl coverage() {
        CoverageInfoImpl coverage = new CoverageInfoImpl(null);
        coverage.setId("sample");
        coverage.setName("sample");
        return coverage;
    }

    /** A coverage whose CRS cannot be read, as a broken catalog entry would answer. */
    private static final class FailingCoverage extends CoverageInfoImpl {

        private static final long serialVersionUID = 1L;

        FailingCoverage() {
            super(null);
        }

        @Override
        public CoordinateReferenceSystem getNativeCRS() {
            throw new IllegalStateException("the CRS of the coverage cannot be read");
        }
    }
}
