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

import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.measure.Unit;
import javax.measure.UnitConverter;

import org.geotools.api.referencing.FactoryException;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.api.referencing.cs.CoordinateSystem;
import org.geotools.api.referencing.cs.CoordinateSystemAxis;
import org.geotools.measure.Units;
import org.geotools.referencing.CRS;
import org.geotools.util.logging.Logging;

/** The unit of the pixel sizes of a file: its symbol, and its length on the ground. */
record GroundUnit(String symbol, double meters) {

    private static final Logger LOGGER = Logging.getLogger(GroundUnit.class);

    /**
     * The length of a degree on the equator of WGS 84, the value used by GeoTools for OGC scale denominators. A sort
     * needs one length for a degree, whatever the latitude.
     */
    private static final double DEGREE_METERS = 6378137.0 * 2.0 * Math.PI / 360;

    private static final String DEGREE_SIGN = "\u00b0";

    /** The unit of the first axis of the CRS of an EPSG code. Empty for an unknown code or a failed lookup. */
    static Optional<GroundUnit> ofEpsg(int code) {
        try {
            Unit<?> unit = unitOfFirstAxis(code);
            return of(unit);
        } catch (FactoryException | RuntimeException failedLookup) {
            // The browser shows a file as unavailable when its read throws a RuntimeException. A failed lookup must not
            // hide the other cells of the file.
            LOGGER.log(Level.FINE, failedLookup, () -> "failed to look up the unit of EPSG:" + code);
            return Optional.empty();
        }
    }

    private static Unit<?> unitOfFirstAxis(int code) throws FactoryException {
        CoordinateReferenceSystem crs = CRS.decode("EPSG:" + code, true);
        CoordinateSystem coordinateSystem = crs.getCoordinateSystem();
        CoordinateSystemAxis firstAxis = coordinateSystem.getAxis(0);
        return firstAxis.getUnit();
    }

    /** Empty for a unit that is neither a length nor an angle. */
    static Optional<GroundUnit> of(Unit<?> unit) {
        if (unit.isCompatible(Units.METRE)) {
            double meters = sizeIn(unit, Units.METRE);
            return Optional.of(new GroundUnit(symbolOf(unit), meters));
        }
        if (unit.isCompatible(Units.DEGREE_ANGLE)) {
            double degrees = sizeIn(unit, Units.DEGREE_ANGLE);
            return Optional.of(new GroundUnit(symbolOf(unit), degrees * DEGREE_METERS));
        }
        return Optional.empty();
    }

    private static double sizeIn(Unit<?> unit, Unit<?> reference) {
        UnitConverter converter = Units.getConverterToAny(unit, reference);
        return converter.convert(1.0);
    }

    /** The symbol written by GeoTools, except for the US survey foot: EPSG abbreviates it ftUS. */
    private static String symbolOf(Unit<?> unit) {
        String symbol = Units.toSymbol(unit);
        if ("ft_survey_us".equals(symbol)) {
            return "ftUS";
        }
        return symbol;
    }

    /** The symbol as written after a number: the degree sign right after it, another symbol after a space. */
    String suffix() {
        if (DEGREE_SIGN.equals(symbol)) {
            return symbol;
        }
        return " " + symbol;
    }
}
