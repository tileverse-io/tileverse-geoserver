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
import static org.assertj.core.api.Assertions.within;

import java.awt.Color;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import org.eclipse.imagen.ROI;
import org.eclipse.imagen.media.range.NoDataContainer;
import org.geotools.api.coverage.grid.GridEnvelope;
import org.geotools.api.geometry.Bounds;
import org.geotools.api.parameter.GeneralParameterValue;
import org.geotools.coverage.grid.GridCoverage2D;
import org.geotools.coverage.grid.GridEnvelope2D;
import org.geotools.coverage.grid.GridGeometry2D;
import org.geotools.coverage.grid.io.AbstractGridFormat;
import org.geotools.coverage.grid.io.OverviewPolicy;
import org.geotools.coverage.util.CoverageUtilities;
import org.geotools.gce.geotiff.GeoTiffReader;
import org.geotools.geometry.GeneralBounds;
import org.geotools.parameter.Parameter;
import org.geotools.util.factory.Hints;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.storage.RangeReader;
import io.tileverse.storage.Storage;
import io.tileverse.storage.StorageConfig;
import io.tileverse.storage.StorageFactory;

import io.tileverse.cog.CogImage;
import io.tileverse.cog.CountingRangeReader;
import io.tileverse.cog.Fixtures;

import io.tileverse.io.ByteRange;

/**
 * Holds {@link CogGridCoverage2DReader}'s read path against the GeoTools {@code GeoTiffReader} reading the same file
 * from disk, and holds each window read to its own tiles.
 *
 * <p>The reference reader specifies what a read produces, not how much of the file is read. It decodes the whole level
 * picked by the request while this reader crops to the request, which is why the windowed cases compare against the
 * reference's pixel grid rather than its extent.
 */
class CogReadTest {

    /** How far two envelopes may differ and still describe the same coverage: a micrometer. */
    private static final double ENVELOPE_TOLERANCE = 1e-6;

    /** How far a grid offset derived from two envelopes may sit from a whole pixel and still count as aligned. */
    private static final double PIXEL_ALIGNMENT_TOLERANCE = 1e-6;

    /** How far a JPEG sample may drift from the reference; every other codec here is lossless. */
    private static final int JPEG_SAMPLE_TOLERANCE = 2;

    /**
     * The most round trips allowed for opening a reader: one, for the first 64 KB of the file. In these small fixtures,
     * that block holds the header, the ghost area, the image directories with their tag values, and the first tile
     * offsets.
     */
    private static final int CONSTRUCTION_READ_BUDGET = 1;

    /** The fixtures' tile size, as {@code generate-fixtures.sh} writes them. */
    private static final int FIXTURE_TILE_SIZE = 256;

    private static final Hints HINTS = new Hints(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER, Boolean.TRUE);

    private CogGridCoverage2DReader reader;
    private GeoTiffReader reference;
    private CountingRangeReader counting;
    private Storage countedStorage;

    @AfterEach
    void disposeReaders() throws IOException {
        if (reader != null) {
            reader.dispose();
        }
        if (reference != null) {
            reference.dispose();
        }
        if (countedStorage != null) {
            countedStorage.close();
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
                Fixtures.COG_NODATA,
                Fixtures.COG_SPARSE);
    }

    /** The fixtures with an overview pyramid: everything but the single-level uncompressed one. */
    static Stream<String> pyramidFixtures() {
        return codecFixtures().filter(fixture -> !Fixtures.COG_NONE.equals(fixture));
    }

    // ----------------------------------------------------------------------------------------
    // Full extent
    // ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void fullExtentReadMatchesTheReferenceReader(String fixture) throws IOException {
        openBoth(fixture);

        GridCoverage2D coverage = reader.read();
        GridCoverage2D referenceCoverage = reference.read();

        assertEnvelopeMatches(coverage.getEnvelope(), referenceCoverage.getEnvelope());
        assertSameImageBounds(coverage, referenceCoverage);
        assertSamplesMatch(coverage, referenceCoverage, 0, 0, sampleTolerance(fixture));
    }

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void fullExtentReadCoversTheWholeCoverage(String fixture) throws IOException {
        openBoth(fixture);

        GridCoverage2D coverage = reader.read();

        assertEnvelopeMatches(coverage.getEnvelope(), reader.getOriginalEnvelope());
        assertThat(asRectangle(coverage.getGridGeometry().getGridRange()))
                .isEqualTo(asRectangle(reader.getOriginalGridRange()));
        assertThat(coverage.getName().toString()).isEqualTo(reader.getGridCoverageNames()[0]);
    }

    // ----------------------------------------------------------------------------------------
    // Windows
    // ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void windowedReadCropsToTheRequestAtFullResolution(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds window = pixelAlignedWindow(200, 400, 300, 300, 1);

        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 300, 300), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(window, 300, 300), overviewPolicyParam());

        assertEnvelopeMatches(coverage.getEnvelope(), window);
        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(300);
        assertThat(coverage.getRenderedImage().getHeight()).isEqualTo(300);
        assertCropOfReference(coverage, referenceCoverage, window, sampleTolerance(fixture));
    }

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void windowedReadRoundsAPartialPixelRequestOutwards(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds full = reader.getOriginalEnvelope();
        GeneralBounds window = boundsOf(
                full.getMinimum(0) + 200.4,
                full.getMaximum(1) - 700.7,
                full.getMinimum(0) + 500.6,
                full.getMaximum(1) - 399.8);

        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 300, 301), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(window, 300, 301), overviewPolicyParam());

        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(301);
        assertThat(coverage.getRenderedImage().getHeight()).isEqualTo(302);
        assertCropOfReference(coverage, referenceCoverage, window, sampleTolerance(fixture));
    }

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void windowedReadOnAnOverviewCropsToTheRequest(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds window = pixelAlignedWindow(100, 200, 150, 150, 2);

        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 150, 150), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(window, 150, 150), overviewPolicyParam());

        assertEnvelopeMatches(coverage.getEnvelope(), window);
        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(150);
        assertCropOfReference(coverage, referenceCoverage, window, sampleTolerance(fixture));
    }

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void windowedReadCombiningAnOverviewWithSubsamplingCropsToTheRequest(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds window = pixelAlignedWindow(0, 0, 64, 64, 8);

        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 64, 64), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(window, 64, 64), overviewPolicyParam());

        assertEnvelopeMatches(coverage.getEnvelope(), window);
        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(64);
        assertThat(coverage.getRenderedImage().getHeight()).isEqualTo(64);
        assertCropOfReference(coverage, referenceCoverage, window, sampleTolerance(fixture));
    }

    /**
     * A window against the level's far edge ends its tile block instead of starting it, and decodes whole only with the
     * source region stated relative to the block: the last 224 columns of the 1024 pixel level are 224 pixels from
     * offset 32 of the block starting at 768. Any other offset makes the decoder clip the region to fewer columns.
     */
    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void windowedReadAgainstTheLevelsFarEdgeDecodesTheWholeRequest(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds farCorner = pixelAlignedWindow(800, 800, 224, 224, 1);

        GridCoverage2D coverage = reader.read(gridGeometryParam(farCorner, 224, 224), overviewPolicyParam());
        GridCoverage2D referenceCoverage =
                reference.read(gridGeometryParam(farCorner, 224, 224), overviewPolicyParam());

        assertEnvelopeMatches(coverage.getEnvelope(), farCorner);
        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(224);
        assertThat(coverage.getRenderedImage().getHeight()).isEqualTo(224);
        assertCropOfReference(coverage, referenceCoverage, farCorner, sampleTolerance(fixture));
    }

    /**
     * The same far edge on the 512 pixel overview: its last 112 columns are 112 pixels from offset 144 of the block
     * starting at 256.
     */
    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void windowedReadAgainstAnOverviewsFarEdgeDecodesTheWholeRequest(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds farCorner = pixelAlignedWindow(800, 800, 224, 224, 1);

        GridCoverage2D coverage = reader.read(gridGeometryParam(farCorner, 112, 112), overviewPolicyParam());
        GridCoverage2D referenceCoverage =
                reference.read(gridGeometryParam(farCorner, 112, 112), overviewPolicyParam());

        assertEnvelopeMatches(coverage.getEnvelope(), farCorner);
        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(112);
        assertThat(coverage.getRenderedImage().getHeight()).isEqualTo(112);
        assertCropOfReference(coverage, referenceCoverage, farCorner, sampleTolerance(fixture));
    }

    @Test
    void aRequestOutsideTheCoverageReadsNothing() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);
        GeneralBounds full = reader.getOriginalEnvelope();
        GeneralBounds elsewhere = boundsOf(
                full.getMaximum(0) + 1000,
                full.getMaximum(1) + 1000,
                full.getMaximum(0) + 2000,
                full.getMaximum(1) + 2000);

        assertThat(reader.read(gridGeometryParam(elsewhere, 100, 100))).isNull();
    }

    // ----------------------------------------------------------------------------------------
    // Overviews
    // ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void coarseRequestReadsAnOverviewAtTheReferenceResolution(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds full = reader.getOriginalEnvelope();

        GridCoverage2D coverage = reader.read(gridGeometryParam(full, 256, 256), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(full, 256, 256), overviewPolicyParam());

        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(256);
        assertEnvelopeMatches(coverage.getEnvelope(), referenceCoverage.getEnvelope());
        assertSameImageBounds(coverage, referenceCoverage);
        assertSamplesMatch(coverage, referenceCoverage, 0, 0, sampleTolerance(fixture));
    }

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void coarserThanTheDeepestOverviewSubsamplesIt(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds full = reader.getOriginalEnvelope();

        GridCoverage2D coverage = reader.read(gridGeometryParam(full, 128, 128), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(full, 128, 128), overviewPolicyParam());

        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(128);
        assertEnvelopeMatches(coverage.getEnvelope(), referenceCoverage.getEnvelope());
        assertSameImageBounds(coverage, referenceCoverage);
        assertSamplesMatch(coverage, referenceCoverage, 0, 0, sampleTolerance(fixture));
    }

    /**
     * An 86 pixel request of the 1024 pixel coverage reads the 256 pixel overview subsampled by three, which does not
     * divide it: the last decoded column covers one column of the level instead of three, and the read must stop at the
     * level's edge instead of running past it.
     */
    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void aSubsamplingThatDoesNotDivideTheLevelStopsAtItsEdge(String fixture) throws IOException {
        openBoth(fixture);
        GeneralBounds full = reader.getOriginalEnvelope();

        GridCoverage2D coverage = reader.read(gridGeometryParam(full, 86, 86), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(full, 86, 86), overviewPolicyParam());

        assertThat(coverage.getRenderedImage().getWidth()).isEqualTo(86);
        assertThat(coverage.getRenderedImage().getHeight()).isEqualTo(86);
        assertEnvelopeMatches(coverage.getEnvelope(), referenceCoverage.getEnvelope());
        assertSameImageBounds(coverage, referenceCoverage);
        assertSamplesMatch(coverage, referenceCoverage, 0, 0, sampleTolerance(fixture));
    }

    // ----------------------------------------------------------------------------------------
    // Band selection and nodata
    // ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void bandSelectionReadsThatBandAlone(String fixture) throws IOException {
        openBoth(fixture);

        GridCoverage2D coverage = reader.read(bandsParam(new int[] {2}));
        GridCoverage2D referenceCoverage = reference.read(bandsParam(new int[] {2}));

        assertThat(coverage.getNumSampleDimensions()).isEqualTo(1);
        assertSameImageBounds(coverage, referenceCoverage);
        assertSamplesMatch(coverage, referenceCoverage, 0, 0, sampleTolerance(fixture));
    }

    @Test
    void bandSelectionPicksTheRequestedBandNotTheFirstOne() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);

        GridCoverage2D firstBand = reader.read(bandsParam(new int[] {0}));
        GridCoverage2D lastBand = reader.read(bandsParam(new int[] {2}));

        assertThat(sampleAt(firstBand, 0, 0, 0)).isNotEqualTo(sampleAt(lastBand, 0, 0, 0));
        assertThat(sampleAt(firstBand, 0, 0, 0)).isEqualTo(sampleAt(reference.read(), 0, 0, 0));
    }

    @Test
    void aSuggestedTileSizeLaysTheDecodedImageOutInThoseTiles() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);

        GridCoverage2D defaultTiles = reader.read();
        GridCoverage2D suggestedTiles = reader.read(suggestedTileSizeParam("128,64"));

        assertThat(defaultTiles.getRenderedImage().getTileWidth()).isEqualTo(FIXTURE_TILE_SIZE);
        assertThat(suggestedTiles.getRenderedImage().getTileWidth()).isEqualTo(128);
        assertThat(suggestedTiles.getRenderedImage().getTileHeight()).isEqualTo(64);
        assertSamplesMatch(suggestedTiles, defaultTiles, 0, 0, 0);
    }

    @Test
    void readAttachesTheDeclaredNoDataLikeTheReferenceReader() throws IOException {
        openBoth(Fixtures.COG_NODATA);

        NoDataContainer noData = CoverageUtilities.getNoDataProperty(reader.read());
        NoDataContainer referenceNoData = CoverageUtilities.getNoDataProperty(reference.read());

        assertThat(referenceNoData).isNotNull();
        assertThat(noData).isNotNull();
        assertThat(noData.getAsSingleValue()).isEqualTo(referenceNoData.getAsSingleValue());
    }

    @Test
    void readAttachesNoNoDataWhenTheFileDeclaresNone() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);

        assertThat(CoverageUtilities.getNoDataProperty(reader.read())).isNull();
    }

    // ----------------------------------------------------------------------------------------
    // Request discipline
    // ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("codecFixtures")
    void openingAReaderStaysWithinItsReadBudget(String fixture) throws IOException {
        openCounted(fixture);

        assertThat(counting.calls())
                .as("opening %s must describe the coverage from its header alone", fixture)
                .isLessThanOrEqualTo(CONSTRUCTION_READ_BUDGET);
    }

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void aWindowCostsOneRoundTripAndOnlyItsOwnTiles(String fixture) throws IOException {
        openCounted(fixture);
        GeneralBounds window = pixelAlignedWindow(200, 400, 300, 300, 1);
        List<String> windowTiles = tileRangeKeys(fullResolutionWindow(200, 400, 300, 300));

        int callsBefore = counting.calls();
        int readsBefore = counting.recorded().size();
        force(reader.read(gridGeometryParam(window, 300, 300), overviewPolicyParam()));

        assertThat(counting.calls() - callsBefore)
                .as("the whole window must cost one round trip")
                .isEqualTo(1);
        assertThat(readsSince(readsBefore))
                .as("only the window's own tiles may be fetched")
                .containsExactlyInAnyOrderElementsOf(windowTiles);
    }

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void aWindowFetchesFarFewerTilesThanTheWholeImage(String fixture) throws IOException {
        openCounted(fixture);
        GeneralBounds window = pixelAlignedWindow(200, 400, 300, 300, 1);
        int windowTilesWithData =
                tileRangeKeys(fullResolutionWindow(200, 400, 300, 300)).size();
        int wholeImageTiles =
                tileRangeKeys(fullResolutionWindow(0, 0, 1024, 1024)).size();

        int readsBefore = counting.recorded().size();
        force(reader.read(gridGeometryParam(window, 300, 300), overviewPolicyParam()));

        assertThat(readsSince(readsBefore)).hasSize(windowTilesWithData).hasSizeLessThan(wholeImageTiles);
    }

    @ParameterizedTest
    @MethodSource("pyramidFixtures")
    void anOverviewReadNeverTouchesTheFullResolutionLevel(String fixture) throws IOException {
        openCounted(fixture);
        GeneralBounds full = reader.getOriginalEnvelope();
        long[] fullResolutionTiles = fullResolutionTileSpan();

        int readsBefore = counting.recorded().size();
        force(reader.read(gridGeometryParam(full, 256, 256), overviewPolicyParam()));

        for (long[] read :
                counting.recorded().subList(readsBefore, counting.recorded().size())) {
            assertThat(intersects(read, fullResolutionTiles))
                    .as(
                            "read [%d, %d) must stay clear of the full resolution tiles [%d, %d)",
                            read[0], read[0] + read[1], fullResolutionTiles[0], fullResolutionTiles[1])
                    .isFalse();
        }
    }

    // ----------------------------------------------------------------------------------------
    // Reuse
    // ----------------------------------------------------------------------------------------

    @Test
    void aReaderServesOneReadAfterAnother() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);
        GeneralBounds first = pixelAlignedWindow(0, 0, 300, 300, 1);
        GeneralBounds second = pixelAlignedWindow(500, 500, 300, 300, 1);

        GridCoverage2D firstCoverage = reader.read(gridGeometryParam(first, 300, 300), overviewPolicyParam());
        GridCoverage2D secondCoverage = reader.read(gridGeometryParam(second, 300, 300), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read();

        assertEnvelopeMatches(firstCoverage.getEnvelope(), first);
        assertEnvelopeMatches(secondCoverage.getEnvelope(), second);
        assertSamplesMatch(firstCoverage, referenceCoverage, 0, 0, 0);
        assertSamplesMatch(secondCoverage, referenceCoverage, 500, 500, 0);
    }

    @Test
    void twoThreadsReadingAtOnceGetTheirOwnWindow() throws Exception {
        openBoth(Fixtures.COG_DEFLATE);
        GeneralBounds first = pixelAlignedWindow(0, 0, 300, 300, 1);
        GeneralBounds second = pixelAlignedWindow(500, 500, 300, 300, 1);

        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<GridCoverage2D> firstRead = threads.submit(readTask(first));
            Future<GridCoverage2D> secondRead = threads.submit(readTask(second));
            GridCoverage2D referenceCoverage = reference.read();

            assertEnvelopeMatches(firstRead.get().getEnvelope(), first);
            assertEnvelopeMatches(secondRead.get().getEnvelope(), second);
            assertSamplesMatch(firstRead.get(), referenceCoverage, 0, 0, 0);
            assertSamplesMatch(secondRead.get(), referenceCoverage, 500, 500, 0);
        } finally {
            threads.shutdownNow();
        }
    }

    /** A read that decodes its pixels on the calling thread, leaving nothing lazy for the assertions to trigger. */
    private Callable<GridCoverage2D> readTask(GeneralBounds window) {
        return () -> {
            GridCoverage2D coverage = reader.read(gridGeometryParam(window, 300, 300), overviewPolicyParam());
            force(coverage);
            return coverage;
        };
    }

    // ----------------------------------------------------------------------------------------
    // Pixel rescaling and input transparent color
    // ----------------------------------------------------------------------------------------

    @Test
    void readRescalesPixelsByTheDeclaredScaleAndOffsetLikeTheReferenceReader() throws IOException {
        openBoth(Fixtures.COG_SCALED);

        GridCoverage2D coverage = reader.read();
        GridCoverage2D referenceCoverage = reference.read();

        assertThat(coverage.getRenderedImage().getSampleModel().getDataType()).isEqualTo(DataBuffer.TYPE_DOUBLE);
        assertThat(sampleDoubleAt(coverage, 10, 10, 0)).isEqualTo(90 * 0.5 - 10);
        assertThat(sampleDoubleAt(coverage, 10, 10, 1)).isEqualTo(140 * 0.25 + 5);
        assertThat(sampleDoubleAt(coverage, 10, 10, 2)).isEqualTo(200 * 2 - 100);
        assertDoubleSamplesMatch(coverage, referenceCoverage);
    }

    @Test
    void readReturnsRawSamplesWhenPixelRescalingIsOff() throws IOException {
        openBoth(Fixtures.COG_SCALED);

        GridCoverage2D coverage = reader.read(rescalePixelsParam(false));
        GridCoverage2D referenceCoverage = reference.read(rescalePixelsParam(false));

        assertThat(coverage.getRenderedImage().getSampleModel().getDataType()).isEqualTo(DataBuffer.TYPE_BYTE);
        assertThat(sampleAt(coverage, 10, 10, 0)).isEqualTo(90);
        assertThat(sampleAt(coverage, 10, 10, 1)).isEqualTo(140);
        assertThat(sampleAt(coverage, 10, 10, 2)).isEqualTo(200);
        assertSamplesMatch(coverage, referenceCoverage, 0, 0, 0);
    }

    @Test
    void bandSelectionRescalesEachSelectedBandWithItsOwnScaleAndOffset() throws IOException {
        openBoth(Fixtures.COG_SCALED);

        GridCoverage2D coverage = reader.read(bandsParam(new int[] {2, 0}));

        assertThat(coverage.getRenderedImage().getSampleModel().getNumBands()).isEqualTo(2);
        assertThat(sampleDoubleAt(coverage, 10, 10, 0)).isEqualTo(200 * 2 - 100);
        assertThat(sampleDoubleAt(coverage, 10, 10, 1)).isEqualTo(90 * 0.5 - 10);
    }

    @Test
    void inputTransparentColorMakesMatchingPixelsTransparentLikeTheReferenceReader() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);
        Color fixtureColor = new Color(90, 140, 200);

        GridCoverage2D coverage = reader.read(inputTransparentColorParam(fixtureColor));
        GridCoverage2D referenceCoverage = reference.read(inputTransparentColorParam(fixtureColor));

        assertThat(coverage.getRenderedImage().getSampleModel().getNumBands()).isEqualTo(4);
        assertThat(sampleAt(coverage, 10, 10, 3))
                .as("alpha of a matching pixel")
                .isEqualTo(0);
        assertSamplesMatch(coverage, referenceCoverage, 0, 0, 0);
    }

    @Test
    void inputTransparentColorLeavesOtherColorsOpaque() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);

        GridCoverage2D coverage = reader.read(inputTransparentColorParam(Color.WHITE));

        assertThat(coverage.getRenderedImage().getSampleModel().getNumBands()).isEqualTo(4);
        assertThat(sampleAt(coverage, 10, 10, 3))
                .as("alpha of a non-matching pixel")
                .isEqualTo(255);
    }

    // ----------------------------------------------------------------------------------------
    // Transparency masks
    // ----------------------------------------------------------------------------------------

    @Test
    void readAttachesTheInternalMaskAsARegionOfInterestLikeTheReferenceReader() throws IOException {
        openBoth(Fixtures.COG_MASKED);

        GridCoverage2D coverage = reader.read();
        GridCoverage2D referenceCoverage = reference.read();

        assertThat(CoverageUtilities.getROIProperty(coverage)).isNotNull();
        assertThat(insideRegionOfInterest(coverage, 299, 500)).as("column 299").isFalse();
        assertThat(insideRegionOfInterest(coverage, 300, 500)).as("column 300").isTrue();
        assertThat(insideRegionOfInterest(coverage, 500, 199)).as("row 199").isFalse();
        assertThat(insideRegionOfInterest(coverage, 500, 200)).as("row 200").isTrue();
        assertRegionOfInterestIsCropOfReference(coverage, referenceCoverage);
    }

    @Test
    void windowedReadCropsTheMaskWithThePixels() throws IOException {
        openBoth(Fixtures.COG_MASKED);
        GeneralBounds window = pixelAlignedWindow(250, 150, 300, 300, 1);

        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 300, 300), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(window, 300, 300), overviewPolicyParam());

        assertThat(insideRegionOfInterest(coverage, 49, 100)).as("column 299").isFalse();
        assertThat(insideRegionOfInterest(coverage, 50, 100)).as("column 300").isTrue();
        assertThat(insideRegionOfInterest(coverage, 100, 49)).as("row 199").isFalse();
        assertThat(insideRegionOfInterest(coverage, 100, 50)).as("row 200").isTrue();
        assertRegionOfInterestIsCropOfReference(coverage, referenceCoverage);
    }

    @Test
    void windowedReadOnAnOverviewTakesTheMaskOfThatOverview() throws IOException {
        openBoth(Fixtures.COG_MASKED);
        GeneralBounds window = pixelAlignedWindow(100, 50, 150, 150, 2);

        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 150, 150), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(window, 150, 150), overviewPolicyParam());

        assertThat(insideRegionOfInterest(coverage, 49, 100))
                .as("overview column 149")
                .isFalse();
        assertThat(insideRegionOfInterest(coverage, 50, 100))
                .as("overview column 150")
                .isTrue();
        assertThat(insideRegionOfInterest(coverage, 100, 49))
                .as("overview row 99")
                .isFalse();
        assertThat(insideRegionOfInterest(coverage, 100, 50))
                .as("overview row 100")
                .isTrue();
        assertRegionOfInterestIsCropOfReference(coverage, referenceCoverage);
    }

    @Test
    void subsampledReadSubsamplesTheMaskWithThePixels() throws IOException {
        openBoth(Fixtures.COG_MASKED);
        GeneralBounds window = pixelAlignedWindow(0, 0, 64, 64, 8);

        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 64, 64), overviewPolicyParam());
        GridCoverage2D referenceCoverage = reference.read(gridGeometryParam(window, 64, 64), overviewPolicyParam());

        assertThat(insideRegionOfInterest(coverage, 37, 40))
                .as("overview column 74")
                .isFalse();
        assertThat(insideRegionOfInterest(coverage, 38, 40))
                .as("overview column 76")
                .isTrue();
        assertThat(insideRegionOfInterest(coverage, 40, 24))
                .as("overview row 48")
                .isFalse();
        assertThat(insideRegionOfInterest(coverage, 40, 25))
                .as("overview row 50")
                .isTrue();
        assertRegionOfInterestIsCropOfReference(coverage, referenceCoverage);
    }

    @Test
    void readAttachesNoRegionOfInterestWhenTheFileHasNoMask() throws IOException {
        openBoth(Fixtures.COG_DEFLATE);

        assertThat(CoverageUtilities.getROIProperty(reader.read())).isNull();
    }

    @Test
    void aMaskedWindowCostsOneRoundTrip() throws IOException {
        openCounted(Fixtures.COG_MASKED);
        GeneralBounds window = pixelAlignedWindow(200, 400, 300, 300, 1);

        int callsBefore = counting.calls();
        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 300, 300), overviewPolicyParam());
        force(coverage);
        CoverageUtilities.getROIProperty(coverage).getAsImage().getData();

        assertThat(counting.calls() - callsBefore)
                .as("the image tiles and the mask tiles must come in one round trip")
                .isEqualTo(1);
    }

    @Test
    void maskedWindowReadsOnlyItsTiles() throws IOException {
        openCounted(Fixtures.COG_MASKED);
        GeneralBounds window = pixelAlignedWindow(200, 400, 300, 300, 1);
        CogImage.WindowAndMask windows = reader.image().windowAndMask(0, new Rectangle(200, 400, 300, 300));
        List<String> expectedTiles =
                new ArrayList<>(tileRangeKeys(windows.pixels().tileRanges()));
        expectedTiles.addAll(tileRangeKeys(windows.mask().orElseThrow().tileRanges()));

        int readsBefore = counting.recorded().size();
        GridCoverage2D coverage = reader.read(gridGeometryParam(window, 300, 300), overviewPolicyParam());
        force(coverage);
        CoverageUtilities.getROIProperty(coverage).getAsImage().getData();

        assertThat(readsSince(readsBefore)).containsExactlyInAnyOrderElementsOf(expectedTiles);
    }

    // ----------------------------------------------------------------------------------------
    // Assertions
    // ----------------------------------------------------------------------------------------

    /**
     * Holds a cropped coverage against the reference's uncropped one: the same resolution, an origin on one of the
     * reference's pixels, a footprint covering the request and at most two pixels wider or taller, and the same samples
     * over that footprint.
     */
    private static void assertCropOfReference(
            GridCoverage2D coverage, GridCoverage2D referenceCoverage, GeneralBounds requested, int tolerance) {
        Bounds cropped = coverage.getEnvelope();
        Bounds whole = referenceCoverage.getEnvelope();
        RenderedImage image = coverage.getRenderedImage();
        RenderedImage referenceImage = referenceCoverage.getRenderedImage();

        double resolutionX = whole.getSpan(0) / referenceImage.getWidth();
        double resolutionY = whole.getSpan(1) / referenceImage.getHeight();
        assertThat(cropped.getSpan(0) / image.getWidth()).isCloseTo(resolutionX, within(ENVELOPE_TOLERANCE));
        assertThat(cropped.getSpan(1) / image.getHeight()).isCloseTo(resolutionY, within(ENVELOPE_TOLERANCE));

        double offsetX = (cropped.getMinimum(0) - whole.getMinimum(0)) / resolutionX;
        double offsetY = (whole.getMaximum(1) - cropped.getMaximum(1)) / resolutionY;
        assertThat(offsetX - Math.round(offsetX))
                .as("the crop must start on one of the reference's own pixels")
                .isBetween(-PIXEL_ALIGNMENT_TOLERANCE, PIXEL_ALIGNMENT_TOLERANCE);
        assertThat(offsetY - Math.round(offsetY))
                .as("the crop must start on one of the reference's own pixel rows")
                .isBetween(-PIXEL_ALIGNMENT_TOLERANCE, PIXEL_ALIGNMENT_TOLERANCE);

        assertThat(cropped.getMinimum(0)).isLessThanOrEqualTo(requested.getMinimum(0) + ENVELOPE_TOLERANCE);
        assertThat(cropped.getMaximum(0)).isGreaterThanOrEqualTo(requested.getMaximum(0) - ENVELOPE_TOLERANCE);
        assertThat(cropped.getMinimum(1)).isLessThanOrEqualTo(requested.getMinimum(1) + ENVELOPE_TOLERANCE);
        assertThat(cropped.getMaximum(1)).isGreaterThanOrEqualTo(requested.getMaximum(1) - ENVELOPE_TOLERANCE);

        assertThat(cropped.getSpan(0))
                .as("the crop must overshoot the request by at most the pixel it rounded out to")
                .isLessThanOrEqualTo(requested.getSpan(0) + 2 * resolutionX);
        assertThat(cropped.getSpan(1))
                .as("the crop must overshoot the request by at most the pixel row it rounded out to")
                .isLessThanOrEqualTo(requested.getSpan(1) + 2 * resolutionY);

        assertSamplesMatch(
                coverage, referenceCoverage, (int) Math.round(offsetX), (int) Math.round(offsetY), tolerance);
    }

    /** Compares samples at twenty points spread over the coverage, at the given pixel offset into the reference. */
    private static void assertSamplesMatch(
            GridCoverage2D coverage, GridCoverage2D referenceCoverage, int offsetX, int offsetY, int tolerance) {
        RenderedImage image = coverage.getRenderedImage();
        RenderedImage referenceImage = referenceCoverage.getRenderedImage();
        Raster data = image.getData();
        Raster referenceData = referenceImage.getData();
        int bands = image.getSampleModel().getNumBands();
        assertThat(bands).isEqualTo(referenceImage.getSampleModel().getNumBands());

        for (int probe = 0; probe < 20; probe++) {
            int x = probe * (image.getWidth() - 1) / 19;
            int y = (19 - probe) * (image.getHeight() - 1) / 19;
            for (int band = 0; band < bands; band++) {
                int sample = data.getSample(image.getMinX() + x, image.getMinY() + y, band);
                int expected = referenceData.getSample(
                        referenceImage.getMinX() + x + offsetX, referenceImage.getMinY() + y + offsetY, band);
                assertThat(sample)
                        .as("sample at %d,%d band %d", x, y, band)
                        .isBetween(expected - tolerance, expected + tolerance);
            }
        }
    }

    private static void assertSameImageBounds(GridCoverage2D coverage, GridCoverage2D referenceCoverage) {
        RenderedImage image = coverage.getRenderedImage();
        RenderedImage referenceImage = referenceCoverage.getRenderedImage();
        assertThat(new Rectangle(image.getMinX(), image.getMinY(), image.getWidth(), image.getHeight()))
                .isEqualTo(new Rectangle(
                        referenceImage.getMinX(),
                        referenceImage.getMinY(),
                        referenceImage.getWidth(),
                        referenceImage.getHeight()));
    }

    /** A grid range as a rectangle: the two grid envelope implementations at play never compare equal to each other. */
    private static Rectangle asRectangle(GridEnvelope gridRange) {
        return new Rectangle(gridRange.getLow(0), gridRange.getLow(1), gridRange.getSpan(0), gridRange.getSpan(1));
    }

    private static void assertEnvelopeMatches(Bounds actual, Bounds expected) {
        assertThat(actual.getMinimum(0)).isCloseTo(expected.getMinimum(0), within(ENVELOPE_TOLERANCE));
        assertThat(actual.getMinimum(1)).isCloseTo(expected.getMinimum(1), within(ENVELOPE_TOLERANCE));
        assertThat(actual.getMaximum(0)).isCloseTo(expected.getMaximum(0), within(ENVELOPE_TOLERANCE));
        assertThat(actual.getMaximum(1)).isCloseTo(expected.getMaximum(1), within(ENVELOPE_TOLERANCE));
    }

    /**
     * Holds a cropped coverage's region of interest against the reference's uncropped one, pixel for pixel at every
     * fourth column and row, at the offset of the crop inside the reference.
     */
    private static void assertRegionOfInterestIsCropOfReference(
            GridCoverage2D coverage, GridCoverage2D referenceCoverage) {
        RenderedImage image = coverage.getRenderedImage();
        Point offset = pixelOffsetInsideReference(coverage, referenceCoverage);
        for (int y = 0; y < image.getHeight(); y += 4) {
            for (int x = 0; x < image.getWidth(); x += 4) {
                boolean expected = insideRegionOfInterest(referenceCoverage, x + offset.x, y + offset.y);
                assertThat(insideRegionOfInterest(coverage, x, y))
                        .as("region of interest at %d,%d", x, y)
                        .isEqualTo(expected);
            }
        }
    }

    /** Where a crop's first pixel sits inside the reference's image, in the reference's own pixels. */
    private static Point pixelOffsetInsideReference(GridCoverage2D coverage, GridCoverage2D referenceCoverage) {
        Bounds cropped = coverage.getEnvelope();
        Bounds whole = referenceCoverage.getEnvelope();
        RenderedImage referenceImage = referenceCoverage.getRenderedImage();
        double resolutionX = whole.getSpan(0) / referenceImage.getWidth();
        double resolutionY = whole.getSpan(1) / referenceImage.getHeight();
        long offsetX = Math.round((cropped.getMinimum(0) - whole.getMinimum(0)) / resolutionX);
        long offsetY = Math.round((whole.getMaximum(1) - cropped.getMaximum(1)) / resolutionY);
        return new Point(Math.toIntExact(offsetX), Math.toIntExact(offsetY));
    }

    /** Whether the coverage's region of interest takes in the pixel at x, y, counted from its image's own origin. */
    private static boolean insideRegionOfInterest(GridCoverage2D coverage, int x, int y) {
        RenderedImage image = coverage.getRenderedImage();
        ROI regionOfInterest = CoverageUtilities.getROIProperty(coverage);
        return regionOfInterest.contains(image.getMinX() + x, image.getMinY() + y);
    }

    // ----------------------------------------------------------------------------------------
    // Fixtures and helpers
    // ----------------------------------------------------------------------------------------

    private static int sampleTolerance(String fixture) {
        return Fixtures.COG_JPEG.equals(fixture) ? JPEG_SAMPLE_TOLERANCE : 0;
    }

    private static int sampleAt(GridCoverage2D coverage, int x, int y, int band) {
        RenderedImage image = coverage.getRenderedImage();
        return image.getData().getSample(image.getMinX() + x, image.getMinY() + y, band);
    }

    private static void force(GridCoverage2D coverage) {
        coverage.getRenderedImage().getData();
    }

    /** The ground bounds of a pixel rectangle of the full resolution image, scaled to the given ground resolution. */
    private GeneralBounds pixelAlignedWindow(int x, int y, int width, int height, double resolution) {
        GeneralBounds full = reader.getOriginalEnvelope();
        double minX = full.getMinimum(0) + x * resolution;
        double maxY = full.getMaximum(1) - y * resolution;
        return boundsOf(minX, maxY - height * resolution, minX + width * resolution, maxY);
    }

    private GeneralBounds boundsOf(double minX, double minY, double maxX, double maxY) {
        GeneralBounds bounds = new GeneralBounds(new double[] {minX, minY}, new double[] {maxX, maxY});
        bounds.setCoordinateReferenceSystem(reader.getCoordinateReferenceSystem());
        return bounds;
    }

    @SuppressWarnings("unchecked")
    private static GeneralParameterValue gridGeometryParam(GeneralBounds envelope, int width, int height) {
        Parameter<GridGeometry2D> parameter =
                (Parameter<GridGeometry2D>) AbstractGridFormat.READ_GRIDGEOMETRY2D.createValue();
        parameter.setValue(new GridGeometry2D(new GridEnvelope2D(0, 0, width, height), envelope));
        return parameter;
    }

    @SuppressWarnings("unchecked")
    private static GeneralParameterValue overviewPolicyParam() {
        Parameter<OverviewPolicy> parameter =
                (Parameter<OverviewPolicy>) AbstractGridFormat.OVERVIEW_POLICY.createValue();
        parameter.setValue(OverviewPolicy.QUALITY);
        return parameter;
    }

    @SuppressWarnings("unchecked")
    private static GeneralParameterValue suggestedTileSizeParam(String tileSize) {
        Parameter<String> parameter = (Parameter<String>) AbstractGridFormat.SUGGESTED_TILE_SIZE.createValue();
        parameter.setValue(tileSize);
        return parameter;
    }

    @SuppressWarnings("unchecked")
    private static GeneralParameterValue bandsParam(int[] selected) {
        Parameter<int[]> parameter = (Parameter<int[]>) AbstractGridFormat.BANDS.createValue();
        parameter.setValue(selected);
        return parameter;
    }

    @SuppressWarnings("unchecked")
    private static GeneralParameterValue rescalePixelsParam(boolean rescale) {
        Parameter<Boolean> parameter = (Parameter<Boolean>) AbstractGridFormat.RESCALE_PIXELS.createValue();
        parameter.setValue(rescale);
        return parameter;
    }

    @SuppressWarnings("unchecked")
    private static GeneralParameterValue inputTransparentColorParam(Color color) {
        Parameter<Color> parameter = (Parameter<Color>) AbstractGridFormat.INPUT_TRANSPARENT_COLOR.createValue();
        parameter.setValue(color);
        return parameter;
    }

    private static double sampleDoubleAt(GridCoverage2D coverage, int x, int y, int band) {
        RenderedImage image = coverage.getRenderedImage();
        return image.getData().getSampleDouble(image.getMinX() + x, image.getMinY() + y, band);
    }

    /** Compares samples as doubles at twenty points spread over two coverages of the same extent. */
    private static void assertDoubleSamplesMatch(GridCoverage2D coverage, GridCoverage2D referenceCoverage) {
        RenderedImage image = coverage.getRenderedImage();
        RenderedImage referenceImage = referenceCoverage.getRenderedImage();
        Raster data = image.getData();
        Raster referenceData = referenceImage.getData();
        int bands = image.getSampleModel().getNumBands();
        assertThat(bands).isEqualTo(referenceImage.getSampleModel().getNumBands());

        for (int probe = 0; probe < 20; probe++) {
            int x = probe * (image.getWidth() - 1) / 19;
            int y = (19 - probe) * (image.getHeight() - 1) / 19;
            for (int band = 0; band < bands; band++) {
                double sample = data.getSampleDouble(image.getMinX() + x, image.getMinY() + y, band);
                double expected =
                        referenceData.getSampleDouble(referenceImage.getMinX() + x, referenceImage.getMinY() + y, band);
                assertThat(sample).as("sample at %d,%d band %d", x, y, band).isEqualTo(expected);
            }
        }
    }

    private List<ByteRange> fullResolutionWindow(int x, int y, int width, int height) {
        return reader.image().window(0, new Rectangle(x, y, width, height)).tileRanges();
    }

    /**
     * The span of the full resolution level's tile data. Whether an overview window stays clear of the level's index
     * arrays is a property of {@link CogImage}, covered by its own tests.
     */
    private long[] fullResolutionTileSpan() {
        CogImage.Level fullResolution = reader.image().levels().get(0);
        List<ByteRange> tiles = fullResolutionWindow(
                0, 0, Math.toIntExact(fullResolution.width()), Math.toIntExact(fullResolution.height()));
        long firstTile = tiles.stream().mapToLong(ByteRange::offset).min().orElseThrow();
        long lastTile = tiles.stream().mapToLong(ByteRange::end).max().orElseThrow();
        return new long[] {firstTile, lastTile};
    }

    private static boolean intersects(long[] read, long[] extent) {
        long readEnd = read[0] + read[1];
        return read[0] < extent[1] && extent[0] < readEnd;
    }

    private List<String> readsSince(int firstRead) {
        List<long[]> recorded = counting.recorded();
        return recorded.subList(firstRead, recorded.size()).stream()
                .map(read -> read[0] + ":" + read[1])
                .toList();
    }

    private static List<String> tileRangeKeys(List<ByteRange> ranges) {
        return ranges.stream()
                .map(range -> range.offset() + ":" + range.length())
                .toList();
    }

    private void openBoth(String fixture) throws IOException {
        reader = new CogGridCoverage2DReader(sourceFor(fixture));
        reference = new GeoTiffReader(Fixtures.path(fixture).toFile());
    }

    /** Opens a reader over an image counting its raw reads. */
    private void openCounted(String fixture) throws IOException {
        CogSource source = sourceFor(fixture);
        URI objectUri = StorageConfig.convertToURI(source.uri());
        Properties params = new Properties();
        params.setProperty("storage.caching.enabled", "false");

        countedStorage = StorageFactory.open(objectUri.resolve("."), params);
        RangeReader raw = countedStorage.openRangeReader(objectUri);
        counting = new CountingRangeReader(raw);
        reader = new CogGridCoverage2DReader(source, HINTS, CogImage.open(counting));
    }

    private static CogSource sourceFor(String fixture) {
        return new CogSource("file://" + Fixtures.path(fixture), new Properties());
    }
}
