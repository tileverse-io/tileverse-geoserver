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

import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

import org.geoserver.catalog.CoverageDimensionInfo;
import org.geoserver.catalog.CoverageInfo;
import org.geoserver.catalog.ResourceInfo;
import org.geotools.api.geometry.Bounds;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.coverage.grid.io.AbstractGridCoverage2DReader;
import org.geotools.referencing.CRS;

import io.tileverse.geotools.cog.CogFormat;
import io.tileverse.geotools.cog.CogSource;

import io.tileverse.geoserver.cog.CogCoverageReaderInputObjectConverter;
import io.tileverse.geoserver.web.storage.migration.CheckResult;
import io.tileverse.geoserver.web.storage.migration.LayerComparison;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

/**
 * Opens the translated store with the reader of the COG store, without saving it, and compares the coverage read from
 * the file with the published ones. The reader is opened outside the resource pool of GeoServer and disposed before the
 * check ends: a check leaves no reader open or cached.
 */
final class CogVerification {

    /** The largest accepted move of a bound, as a share of the span of the bounds read from the file. */
    private static final double BOUNDS_TOLERANCE = 1e-6;

    /** Shown for a CRS without identifier. */
    private static final String NO_CRS = "none";

    private static final String CANNOT_OPEN = "CogMigration.cannotOpen";
    private static final String CRS_DIFFERS = "CogMigration.crsDiffers";
    private static final String BOUNDS_DIFFER = "CogMigration.boundsDiffer";
    private static final String BANDS_DIFFER = "CogMigration.bandsDiffer";

    /** Opens the translated store as GeoServer opens a COG store. */
    private final CogFormat format = new CogFormat();

    /** Compares the coverages with the translated store. The returned plan is the given one. */
    CheckResult verify(List<ResourceInfo> resources, MigrationPlan plan) {
        FoundCoverage found;
        try {
            found = read(plan);
        } catch (IOException | RuntimeException e) {
            return cannotOpen(plan, e);
        }
        List<LayerComparison> layers = coveragesOf(resources).stream()
                .map(coverage -> compare(coverage, found))
                .toList();
        return new CheckResult(plan, layers, List.of());
    }

    /** Opens the translated store, reads what the comparison needs, and disposes the reader. */
    private FoundCoverage read(MigrationPlan plan) throws IOException {
        AbstractGridCoverage2DReader reader = format.getReader(sourceOf(plan));
        try {
            return FoundCoverage.of(reader);
        } finally {
            reader.dispose();
        }
    }

    /** The input of the reader, built from the plan as GeoServer builds it from a COG store. */
    private static CogSource sourceOf(MigrationPlan plan) {
        String url = plan.targetUrl().orElseThrow(() -> new IllegalStateException("The plan has no URL"));
        Map<String, Serializable> parameters = plan.targetParameters();
        Properties storageParameters = CogCoverageReaderInputObjectConverter.storageParams(parameters);
        return new CogSource(url, storageParameters);
    }

    private static List<CoverageInfo> coveragesOf(List<ResourceInfo> resources) {
        return resources.stream()
                .filter(CoverageInfo.class::isInstance)
                .map(CoverageInfo.class::cast)
                .toList();
    }

    /** The coverage keeps its layer, and the plan blanks its native name. */
    private static LayerComparison compare(CoverageInfo coverage, FoundCoverage found) {
        List<MigrationNote> notes = new ArrayList<>();
        crsNote(coverage.getNativeCRS(), found.crs()).ifPresent(notes::add);
        boundsNote(coverage.getNativeBoundingBox(), found.bounds()).ifPresent(notes::add);
        bandsNote(coverage.getDimensions(), found.bands()).ifPresent(notes::add);
        String nativeName = Objects.requireNonNullElse(coverage.getNativeCoverageName(), "");
        return new LayerComparison(coverage.getId(), coverage.getName(), nativeName, "", notes);
    }

    /** A coverage saved without CRS is not compared. */
    private static Optional<MigrationNote> crsNote(CoordinateReferenceSystem saved, CoordinateReferenceSystem found) {
        if (saved == null || CRS.equalsIgnoreMetadata(saved, found)) {
            return Optional.empty();
        }
        return Optional.of(MigrationNote.difference(CRS_DIFFERS, identifierOf(saved), identifierOf(found)));
    }

    private static String identifierOf(CoordinateReferenceSystem crs) {
        String identifier = CRS.toSRS(crs);
        return identifier == null ? NO_CRS : identifier;
    }

    /** A coverage saved without bounds is not compared. */
    private static Optional<MigrationNote> boundsNote(Bounds saved, Bounds found) {
        if (saved == null || !boundsDiffer(saved, found)) {
            return Optional.empty();
        }
        return Optional.of(MigrationNote.difference(BOUNDS_DIFFER));
    }

    /** Whether a bound moved by more than {@link #BOUNDS_TOLERANCE} of the span of the found bounds on its axis. */
    private static boolean boundsDiffer(Bounds saved, Bounds found) {
        int dimensions = Math.min(saved.getDimension(), found.getDimension());
        for (int axis = 0; axis < dimensions; axis++) {
            double tolerance = found.getSpan(axis) * BOUNDS_TOLERANCE;
            double minimumMove = Math.abs(saved.getMinimum(axis) - found.getMinimum(axis));
            double maximumMove = Math.abs(saved.getMaximum(axis) - found.getMaximum(axis));
            if (minimumMove > tolerance || maximumMove > tolerance) {
                return true;
            }
        }
        return false;
    }

    /** A coverage saved without dimensions is not compared. */
    private static Optional<MigrationNote> bandsNote(List<CoverageDimensionInfo> saved, int found) {
        if (saved == null || saved.isEmpty() || saved.size() == found) {
            return Optional.empty();
        }
        String savedCount = String.valueOf(saved.size());
        return Optional.of(MigrationNote.difference(BANDS_DIFFER, savedCount, String.valueOf(found)));
    }

    private static CheckResult cannotOpen(MigrationPlan plan, Exception failure) {
        String reason =
                Objects.toString(failure.getMessage(), failure.getClass().getName());
        MigrationNote note = MigrationNote.blocker(CANNOT_OPEN, plan.scrub(reason));
        return new CheckResult(plan, List.of(), List.of(note));
    }

    /**
     * What the comparison needs from the reader, read before it is disposed.
     *
     * @param crs the CRS of the coverage
     * @param bounds the bounds of the coverage in its CRS
     * @param bands the number of bands of the coverage
     */
    private record FoundCoverage(CoordinateReferenceSystem crs, Bounds bounds, int bands) {

        static FoundCoverage of(AbstractGridCoverage2DReader reader) throws IOException {
            int bands = reader.getImageLayout().getSampleModel(null).getNumBands();
            return new FoundCoverage(reader.getCoordinateReferenceSystem(), reader.getOriginalEnvelope(), bands);
        }
    }
}
