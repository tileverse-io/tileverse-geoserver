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
package io.tileverse.geoserver.cog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.awt.image.SampleModel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Properties;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.CatalogBuilder;
import org.geoserver.catalog.CatalogFactory;
import org.geoserver.catalog.CoverageDimensionCustomizerReader;
import org.geoserver.catalog.CoverageInfo;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.CoverageView;
import org.geoserver.catalog.CoverageView.CompositionType;
import org.geoserver.catalog.CoverageView.CoverageBand;
import org.geoserver.catalog.CoverageView.EnvelopeCompositionType;
import org.geoserver.catalog.CoverageView.InputCoverageBand;
import org.geoserver.catalog.CoverageView.SelectedResolution;
import org.geoserver.catalog.CoverageViewReader;
import org.geoserver.catalog.NamespaceInfo;
import org.geoserver.catalog.WorkspaceInfo;
import org.geoserver.catalog.impl.CatalogImpl;
import org.geotools.api.parameter.GeneralParameterValue;
import org.geotools.api.parameter.ParameterValue;
import org.geotools.api.util.InternationalString;
import org.geotools.coverage.grid.GridCoverage2D;
import org.geotools.coverage.grid.GridEnvelope2D;
import org.geotools.coverage.grid.GridGeometry2D;
import org.geotools.coverage.grid.io.AbstractGridCoverage2DReader;
import org.geotools.coverage.grid.io.AbstractGridFormat;
import org.geotools.coverage.grid.io.GridCoverage2DReader;
import org.geotools.geometry.GeneralBounds;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.tileverse.cog.Fixtures;

import io.tileverse.geotools.cog.CogFormat;
import io.tileverse.geotools.cog.CogSource;

/**
 * Reads a directory store through GeoServer's own code: the coverage built by {@link CatalogBuilder} when a coverage is
 * published, the {@link CoverageDimensionCustomizerReader} wrapped around the store reader by the resource pool for a
 * published coverage, and the {@link CoverageViewReader} composing a coverage view from the coverages of the store.
 */
class CogCollectionCatalogTest {

    @TempDir
    Path folder;

    private AbstractGridCoverage2DReader reader;

    @AfterEach
    void disposeReader() {
        if (reader != null) {
            reader.dispose();
        }
    }

    @Test
    void theCoveragesOfADirectoryStoreBuildAndReadThroughGeoServersWrappers() throws Exception {
        copyFixture(Fixtures.COG_DEFLATE, "deflate.tif");
        copyFixture(Fixtures.COG_LZW, "lzw.tif");
        reader = openStore();
        CatalogBuilder builder = catalogBuilderOverTheStore();

        assertThat(reader.getGridCoverageNames()).containsExactly("deflate", "lzw");
        for (String nativeName : reader.getGridCoverageNames()) {
            CoverageInfo coverageInfo = builder.buildCoverage(reader, nativeName, null);
            assertThat(coverageInfo.getNativeCoverageName()).isEqualTo(nativeName);
            assertThat(coverageInfo.getNativeBoundingBox().isEmpty()).isFalse();

            GridCoverage2D coverage = wrapAsPublished(nativeName, coverageInfo).read(nativeName);

            assertThat(coverage.getName().toString()).isEqualTo(nativeName);
            assertHasPixels(coverage);
        }
    }

    @Test
    void aOneCoverageStoreReadsThroughAWrapperWithoutANativeName() throws Exception {
        copyFixture(Fixtures.COG_DEFLATE, "only.tif");
        reader = openStore();
        CatalogBuilder builder = catalogBuilderOverTheStore();
        CoverageInfo coverageInfo = builder.buildCoverage(reader, null, null);
        assertThat(coverageInfo.getNativeCoverageName()).isNull();
        assertThat(coverageInfo.getName()).isEqualTo("only");

        GridCoverage2D coverage = wrapAsPublished(null, coverageInfo).read();

        assertHasPixels(coverage);
    }

    @Test
    void aCoverageViewTakesOneBandFromEachOfThreeCoveragesOfAFolderStore() throws Exception {
        copyFixture(Fixtures.COG_DEFLATE, "B04.tif");
        copyFixture(Fixtures.COG_DEFLATE, "B03.tif");
        copyFixture(Fixtures.COG_DEFLATE, "B02.tif");
        reader = openStore();
        CoverageView view = viewOver("B04", "B03", "B02");

        GridCoverage2DReader viewReader = CoverageViewReader.wrap(reader, view, null, null);
        GeneralParameterValue[] overviewRequest = wholeExtentAt(viewReader, 64);
        GridCoverage2D composite = viewReader.read(overviewRequest);

        RenderedImage compositeImage = composite.getRenderedImage();
        SampleModel sampleModel = compositeImage.getSampleModel();
        assertThat(sampleModel.getNumBands()).isEqualTo(3);
        int[] samples = topLeftSamples(composite);
        assertThat(samples)
                .as("band 0 of the three inputs; the bands of one input hold 90, 140 and 200")
                .containsExactly(90, 90, 90);
    }

    @Test
    void aCoverageOfAFolderOverItsLimitBuildsAndReadsByName() throws Exception {
        copyFixture(Fixtures.COG_NONE, "a.tif");
        copyFixture(Fixtures.COG_LZW, "b.tif");
        CogSource limited = new CogSource(folderUrl(), new Properties(), OptionalInt.of(1));
        reader = new CogFormat().getReader(limited);
        CatalogBuilder builder = catalogBuilderOverTheStore();
        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("cannot list ");

        CoverageInfo coverageInfo = builder.buildCoverage(reader, "b", null);

        assertThat(coverageInfo.getNativeCoverageName()).isEqualTo("b");
        ReferencedEnvelope builtBounds = coverageInfo.getNativeBoundingBox();
        assertThat(builtBounds.getWidth())
                .as("the 1024 m of b.tif; a.tif spans 256 m")
                .isEqualTo(1024.0);
        GridCoverage2D coverage = wrapAsPublished("b", coverageInfo).read("b");
        InternationalString publishedName = coverage.getName();
        assertThat(publishedName.toString()).isEqualTo("b");
        RenderedImage readImage = coverage.getRenderedImage();
        assertThat(readImage.getWidth())
                .as("the 1024 pixels of b.tif; a.tif has 256")
                .isEqualTo(1024);
        assertHasPixels(coverage);
    }

    private AbstractGridCoverage2DReader openStore() {
        CogSource source = new CogSource(folderUrl(), new Properties());
        return new CogFormat().getReader(source);
    }

    /** A catalog builder over a COG store of the test folder, as the new-layer page and the REST API use it. */
    private CatalogBuilder catalogBuilderOverTheStore() {
        Catalog catalog = new CatalogImpl();
        CatalogFactory factory = catalog.getFactory();
        WorkspaceInfo workspace = factory.createWorkspace();
        workspace.setName("rasters");
        catalog.add(workspace);
        NamespaceInfo namespace = factory.createNamespace();
        namespace.setPrefix("rasters");
        namespace.setURI("https://tileverse.io/rasters");
        catalog.add(namespace);
        CoverageStoreInfo store = factory.createCoverageStore();
        store.setWorkspace(workspace);
        store.setName("cogs");
        store.setType("COG");
        store.setURL(folderUrl());
        store.setEnabled(true);
        catalog.add(store);
        CatalogBuilder builder = new CatalogBuilder(catalog);
        builder.setStore(store);
        return builder;
    }

    /** Wraps the store reader as GeoServer's resource pool does for a published coverage. */
    private GridCoverage2DReader wrapAsPublished(String nativeName, CoverageInfo coverageInfo) {
        return (GridCoverage2DReader) CoverageDimensionCustomizerReader.wrap(reader, nativeName, coverageInfo);
    }

    /** A view of one band per named coverage, as built by the coverage view page of GeoServer. */
    private static CoverageView viewOver(String... coverageNames) {
        List<CoverageBand> bands = new ArrayList<>();
        for (int index = 0; index < coverageNames.length; index++) {
            String coverageName = coverageNames[index];
            InputCoverageBand firstBand = new InputCoverageBand(coverageName, "0");
            List<InputCoverageBand> inputs = List.of(firstBand);
            String definition = coverageName + CoverageView.BAND_SEPARATOR + "0";
            CoverageBand band = new CoverageBand(inputs, definition, index, CompositionType.BAND_SELECT);
            bands.add(band);
        }
        return new CoverageView("composite", bands, EnvelopeCompositionType.INTERSECTION, SelectedResolution.BEST);
    }

    /** A request for the whole extent of the view on a small grid: an overview read. */
    private static GeneralParameterValue[] wholeExtentAt(GridCoverage2DReader viewReader, int pixels) {
        GeneralBounds extent = viewReader.getOriginalEnvelope();
        GridEnvelope2D gridRange = new GridEnvelope2D(0, 0, pixels, pixels);
        GridGeometry2D grid = new GridGeometry2D(gridRange, extent);
        ParameterValue<GridGeometry2D> requested = AbstractGridFormat.READ_GRIDGEOMETRY2D.createValue();
        requested.setValue(grid);
        return new GeneralParameterValue[] {requested};
    }

    /** The samples of the top left pixel, one per band. */
    private static int[] topLeftSamples(GridCoverage2D coverage) {
        RenderedImage image = coverage.getRenderedImage();
        Rectangle topLeft = new Rectangle(image.getMinX(), image.getMinY(), 1, 1);
        Raster pixel = image.getData(topLeft);
        return pixel.getPixel(image.getMinX(), image.getMinY(), (int[]) null);
    }

    /** Decodes the top left pixel, through the per-object reader opened for the coverage. */
    private static void assertHasPixels(GridCoverage2D coverage) {
        RenderedImage image = coverage.getRenderedImage();
        Raster topLeft = image.getData(new Rectangle(image.getMinX(), image.getMinY(), 1, 1));
        assertThat(image.getWidth()).isPositive();
        assertThat(image.getHeight()).isPositive();
        assertThat(topLeft.getNumBands()).isPositive();
    }

    private void copyFixture(String fixture, String key) throws IOException {
        Files.copy(Fixtures.path(fixture), folder.resolve(key));
    }

    /** The test folder as a directory URL, ending with the slash added by {@code Path.toUri()}. */
    private String folderUrl() {
        return folder.toUri().toString();
    }
}
