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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import java.util.stream.Stream;

import org.eclipse.imagen.media.range.NoDataContainer;
import org.geotools.api.data.DataSourceException;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.api.referencing.datum.PixelInCell;
import org.geotools.coverage.grid.GridCoverage2D;
import org.geotools.coverage.util.CoverageUtilities;
import org.geotools.gce.geotiff.GeoTiffReader;
import org.geotools.geometry.GeneralBounds;
import org.geotools.referencing.CRS;
import org.geotools.util.factory.Hints;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.cog.CogImage;
import io.tileverse.cog.CogVerificationException;
import io.tileverse.cog.Fixtures;

/**
 * Holds {@link CogGridCoverage2DReader}'s georeferencing against the GeoTools {@code GeoTiffReader} reading the same
 * file from disk: the coordinate reference system, grid geometry and resolution ladder must match, although this reader
 * derives them from a synthetic directory.
 */
class CogReaderInitTest {

    /** How far two envelopes may differ and still describe the same coverage: a micrometer, in the metric fixtures. */
    private static final double ENVELOPE_TOLERANCE = 1e-6;

    private CogGridCoverage2DReader reader;
    private GeoTiffReader reference;

    @AfterEach
    void disposeReaders() {
        if (reader != null) {
            reader.dispose();
        }
        if (reference != null) {
            reference.dispose();
        }
    }

    static Stream<String> codecFixtures() {
        return Stream.of(
                Fixtures.COG_NONE,
                Fixtures.COG_DEFLATE,
                Fixtures.COG_LZW,
                Fixtures.COG_JPEG,
                Fixtures.COG_ZSTD,
                Fixtures.COG_BIGTIFF,
                Fixtures.COG_NODATA);
    }

    /** Each fixture with its number of image levels; only the single-tile fixture has no overviews. */
    static Stream<Arguments> fixtureImageLevels() {
        return Stream.of(
                Arguments.of(Fixtures.COG_NONE, 1),
                Arguments.of(Fixtures.COG_DEFLATE, 3),
                Arguments.of(Fixtures.COG_LZW, 3),
                Arguments.of(Fixtures.COG_JPEG, 3),
                Arguments.of(Fixtures.COG_ZSTD, 3),
                Arguments.of(Fixtures.COG_BIGTIFF, 3),
                Arguments.of(Fixtures.COG_NODATA, 3));
    }

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void coordinateReferenceSystemMatchesTheReferenceReader(String fixture) throws IOException {
        openBoth(fixture);

        CoordinateReferenceSystem crs = reader.getCoordinateReferenceSystem();

        assertThat(CRS.equalsIgnoreMetadata(crs, reference.getCoordinateReferenceSystem()))
                .as("%s must decode to the CRS the reference reader finds, got %s", fixture, crs)
                .isTrue();
    }

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void envelopeMatchesTheReferenceReader(String fixture) throws IOException {
        openBoth(fixture);

        GeneralBounds envelope = reader.getOriginalEnvelope();
        GeneralBounds referenceEnvelope = reference.getOriginalEnvelope();

        assertThat(envelope.getDimension()).isEqualTo(referenceEnvelope.getDimension());
        assertThat(envelope.getLowerCorner().getCoordinate())
                .usingComparatorWithPrecision(ENVELOPE_TOLERANCE)
                .containsExactly(referenceEnvelope.getLowerCorner().getCoordinate());
        assertThat(envelope.getUpperCorner().getCoordinate())
                .usingComparatorWithPrecision(ENVELOPE_TOLERANCE)
                .containsExactly(referenceEnvelope.getUpperCorner().getCoordinate());
        assertThat(CRS.equalsIgnoreMetadata(
                        envelope.getCoordinateReferenceSystem(), reader.getCoordinateReferenceSystem()))
                .as("the envelope must be stamped with the coverage's own CRS")
                .isTrue();
    }

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void gridRangeMatchesTheReferenceReader(String fixture) throws IOException {
        openBoth(fixture);

        assertThat(reader.getOriginalGridRange()).isEqualTo(reference.getOriginalGridRange());
    }

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void gridToWorldMatchesTheReferenceReaderAtBothPixelAnchors(String fixture) throws IOException {
        openBoth(fixture);

        assertThat(reader.getOriginalGridToWorld(PixelInCell.CELL_CENTER))
                .isEqualTo(reference.getOriginalGridToWorld(PixelInCell.CELL_CENTER));
        assertThat(reader.getOriginalGridToWorld(PixelInCell.CELL_CORNER))
                .as("the half pixel between a pixel's center and its corner must land the same way")
                .isEqualTo(reference.getOriginalGridToWorld(PixelInCell.CELL_CORNER));
    }

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void resolutionLevelsMatchTheReferenceReader(String fixture) throws IOException {
        openBoth(fixture);

        assertThat(reader.getResolutionLevels()).isDeepEqualTo(reference.getResolutionLevels());
    }

    @ParameterizedTest
    @MethodSource("fixtureImageLevels")
    void resolutionLadderHasOneLevelPerImageIfd(String fixture, int expectedLevels) throws IOException {
        openBoth(fixture);

        assertThat(reader.image().levels()).hasSize(expectedLevels);
        assertThat(reader.getResolutionLevels()).hasDimensions(expectedLevels, 2);
        assertThat(reference.getResolutionLevels())
                .as("the reference reader must see the same pyramid depth")
                .hasDimensions(expectedLevels, 2);
    }

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void coverageNameIsTheObjectNameWithoutItsExtension(String fixture) throws IOException {
        openBoth(fixture);
        Path path = Fixtures.path(fixture);
        String fileName = path.getFileName().toString();
        String expectedName = fileName.substring(0, fileName.lastIndexOf('.'));

        assertThat(reader.getGridCoverageNames()).containsExactly(expectedName);
        assertThat(reader.getGridCoverageNames()).isEqualTo(reference.getGridCoverageNames());
        assertThat(reader.getOriginalEnvelope(expectedName))
                .as("the reader must answer to the name it publishes")
                .isEqualTo(reader.getOriginalEnvelope());
    }

    @Test
    void aReaderConstructedWithACoverageNameNamesItsCoveragesWithIt() throws IOException {
        String uri = "file://" + Fixtures.path(Fixtures.COG_DEFLATE);
        Hints hints = new Hints(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER, Boolean.TRUE);
        CogImage image = CogImage.open(uri, new Properties());

        reader = new CogGridCoverage2DReader(new CogSource(uri, new Properties()), hints, image, "scenes.b04");

        assertThat(reader.getGridCoverageNames()).containsExactly("scenes.b04");
        assertThat(reader.read().getName().toString()).isEqualTo("scenes.b04");
    }

    @Test
    void noDataMatchesTheReferenceReader() throws IOException {
        openBoth(Fixtures.COG_NODATA);

        GridCoverage2D referenceCoverage = reference.read();
        try {
            NoDataContainer referenceNoData = CoverageUtilities.getNoDataProperty(referenceCoverage);
            assertThat(referenceNoData)
                    .as("the reference reader must attach the file's declared nodata to its coverage")
                    .isNotNull();
            assertThat(reader.noData()).isEqualTo(referenceNoData.getAsSingleValue());
        } finally {
            referenceCoverage.dispose(true);
        }
    }

    @Test
    void noDataIsAbsentWhenTheFileDeclaresNone() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);

        assertThat(reader.noData()).isNull();
    }

    @Test
    void disposeClosesTheImage() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);
        CogImage image = reader.image();
        Rectangle firstPixel = new Rectangle(0, 0, 1, 1);

        reader.dispose();

        assertThatThrownBy(() -> image.window(0, firstPixel))
                .as("a disposed reader has closed the image it read")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsAFileThatIsNotACloudOptimizedGeoTiff() {
        CogSource source = sourceFor(Fixtures.REJECT_STRIPPED);

        assertThatThrownBy(() -> new CogGridCoverage2DReader(source))
                .isInstanceOf(DataSourceException.class)
                .hasCauseInstanceOf(CogVerificationException.class);
    }

    @Test
    void aRejectedFileIsReportedWithTheVerificationReason() {
        CogSource source = sourceFor(Fixtures.REJECT_STRIPPED);

        assertThatThrownBy(() -> new CogGridCoverage2DReader(source))
                .hasMessageStartingWith(source.uri() + " is not a Cloud Optimized GeoTIFF: ")
                .hasMessageContaining("stripped TIFF")
                .hasMessageContaining("gdal_translate");
    }

    @Test
    void aMissingObjectIsReportedWithTheStorageFailure() {
        String missingObject = "file://" + Fixtures.path(Fixtures.COG_DEFLATE).getParent() + "/does-not-exist.tif";
        CogSource source = new CogSource(missingObject, new Properties());

        Throwable failure = catchThrowable(() -> new CogGridCoverage2DReader(source));

        assertThat(failure).isInstanceOf(DataSourceException.class);
        assertThat(failure.getCause().getMessage()).isNotBlank();
        assertThat(failure.getMessage())
                .isEqualTo("cannot open the Cloud Optimized GeoTIFF at " + missingObject + ": "
                        + failure.getCause().getMessage());
    }

    private void openBoth(String fixture) throws IOException {
        reader = new CogGridCoverage2DReader(sourceFor(fixture));
        reference = new GeoTiffReader(Fixtures.path(fixture).toFile());
    }

    private static CogSource sourceFor(String fixture) {
        return new CogSource("file://" + Fixtures.path(fixture), new Properties());
    }
}
