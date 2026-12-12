/*
 *
 * APRSPacketSuite
 * Copyright (c) 2026 John Rokicki KC1VMZ
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
 * License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with this program. If not, see
 * https://www.gnu.org/licenses/.
 *
 * http://www.kc1vmz.com
 */
package com.kc1vmz.aprs.suite;

import static com.kc1vmz.aprs.suite.SuiteStore.bad;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class PacketFormats {
    static final Set<String> STATION_FIELDS = Set.of("latitude", "longitude", "symbolTable", "symbol",
            "destination", "path");
    private static final DateTimeFormatter UTC_TIMESTAMP = DateTimeFormatter
            .ofPattern("ddHHmm'z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    record Choice(String value, String label) {}
    record Field(String key, String label, boolean required, boolean station, String initial, List<Choice> choices) {}
    record Format(String id, int version, String type, String label, List<Field> fields, boolean generatedDestination) {}

    private static final List<Field> POSITION = List.of(
            field("latitude", "Latitude (decimal degrees)", true),
            field("longitude", "Longitude (decimal degrees)", true),
            value("symbolTable", "Symbol table", "/", true),
            value("symbol", "Symbol", ">", true));
    private static final String TIMESTAMP_LABEL = "Timestamp (DDHHMMz, DDHHMM/, HHMMSSh, or now)";
    private static final List<Field> TIME = List.of(value("timestamp", TIMESTAMP_LABEL, "now", true));
    private static final Field OPTIONAL_TIME = field("timestamp", TIMESTAMP_LABEL + " · optional", false);
    private static final Field COMMENT = field("comment", "Comment", false);
    private static final List<Field> FREQUENCY = List.of(
            field("frequencyMHz", "Frequency (MHz)", false),
            field("toneHz", "CTCSS tone (Hz or off)", false),
            field("offsetKHz", "Repeater offset (kHz, signed)", false));
    private static final Field BULLETIN_ID = field("bulletinId", "Bulletin number (0–9)", true);
    private static final Field BULLETIN_TEXT = field("text", "Bulletin text", true);
    private static final List<Field> NWS_HEADER = List.of(
            value("nwsCategory", "NWS category (e.g. WARN)", "WARN", true),
            value("nwsExpiry", "UTC expiration (DDHHMMz or now)", "now", true),
            field("nwsAdvisory", "Advisory type (e.g. THUNDER STORM)", true));
    private static final Field NWS_REFERENCE = field("nwsReference", "Reference ID (optional)", false);
    private static final Pattern NWS_ZONE = Pattern.compile("([A-Z]{2}[CZ])?([0-9]{1,3})(?:>([0-9]{1,3}))?");
    private static final int[] STATUS_POWER_WATTS = {10, 40, 90, 160, 250, 360, 490, 640, 810, 1000,
            1210, 1440, 1690, 1960, 2250, 2560, 2890, 3240, 3610, 4000, 4410, 4840, 5290, 5760, 6250, 6760, 7290};
    private static final List<Field> STATUS_FIELDS = List.of(field("statusText", "Status text", false),
            headingField(), powerField());
    private static final Field MESSAGING = choices("messaging", "Messaging capability",
            new Choice("false", "No messaging"), new Choice("true", "Messaging capable"));
    private static final Field AMBIGUITY = choices("ambiguity", "Position ambiguity",
            new Choice("0", "None"), new Choice("1", "1 digit"), new Choice("2", "2 digits"),
            new Choice("3", "3 digits"), new Choice("4", "4 digits"));
    private static final Field COURSE = field("course", "Course (degrees)", false);
    private static final Field SPEED = field("speed", "Speed (knots)", false);
    private static final Field ALTITUDE = field("altitudeFeet", "Altitude (feet)", false);
    private static final Field ALTITUDE_METERS = field("altitudeMeters", "Altitude (meters)", false);
    private static final Field NMEA_TIME = value("nmeaTime", "UTC time (HH:MM:SS or now)", "now", true);
    private static final List<Field> NMEA_RMC = List.of(NMEA_TIME, value("nmeaDate", "UTC date (YYYY-MM-DD or now)", "now", true),
            COURSE, SPEED);
    private static final List<Field> GPS_SYMBOL_ADDRESS = List.of(
            value("gpsSymbolAddress", "GPS symbol destination (e.g. GPSC30 or GPSNV3)", "GPSC30", true));
    private static final List<Field> UNCOMPRESSED = List.of(MESSAGING, AMBIGUITY, COURSE, SPEED, ALTITUDE, COMMENT);
    private static final List<Field> RADIO_POSITION = List.of(MESSAGING, OPTIONAL_TIME, COMMENT);
    private static final List<Field> ANTENNA = List.of(
            radioChoices("antennaHeightFeet", "Antenna height above average terrain", " ft", code -> 10 << code),
            radioChoices("antennaGainDbi", "Antenna gain", " dBi", code -> code),
            radioChoices("antennaDirection", "Direction of maximum gain", "°", code -> 45 * code));
    private static final List<Field> RADIO_RANGE = List.of(field("radioRangeMiles", "Radio range (miles)", true));
    private static final Field POWER = radioChoices("powerWatts", "Transmitter power", " W", code -> code * code);
    private static final Field SIGNAL_STRENGTH = field("signalStrength", "Signal strength (0–9)", true);
    private static final List<Field> REPORT_EXTENSION = List.of(
            choices("dataExtension", "Data extension", new Choice("none", "None"),
                    new Choice("course-speed", "Course and speed"), new Choice("phg", "Power, height, gain and directivity (PHG)"),
                    new Choice("range", "Radio range (RNG)"), new Choice("dfs", "Direction-finding signal strength (DFS)")),
            COURSE, SPEED, POWER, RADIO_RANGE.getFirst(), SIGNAL_STRENGTH);
    private static final List<Field> BASE91_TELEMETRY = telemetryChannels("base91");
    private static final List<Field> TELEMETRY_ADDRESSEE = List.of(
            field("addressee", "Telemetry station (blank uses transmitting callsign and SSID)", false));
    private static final List<Field> WEATHER_READINGS = List.of(
            field("gust", "Wind gust (mph)", false),
            field("temperature", "Temperature (°F)", false),
            field("rainHour", "Rain in past hour (hundredths of an inch)", false),
            field("rain24Hours", "Rain in past 24 hours (hundredths of an inch)", false),
            field("rainMidnight", "Rain since midnight (hundredths of an inch)", false),
            field("humidity", "Humidity (1–100%)", false),
            field("pressure", "Pressure (tenths of a millibar)", false),
            field("solarIrradiance", "Solar irradiance (W/m², leave one rain field blank)", false),
            field("snowfall", "Snowfall in past 24 hours (inches)", false),
            field("rainCounter", "Raw rain counter", false),
            field("softwareCode", "Weather software code", false),
            field("weatherUnit", "Weather unit code", false), COMMENT);
    private static final List<Field> OBJECT_NAME = List.of(field("objectName", "Object name", true));
    private static final List<Field> ITEM_NAME = List.of(field("itemName", "Item name (3–9 characters)", true));
    private static final List<Field> SIGNPOST = List.of(
            choices("reportState", "Report state", new Choice("live", "Live"), new Choice("killed", "Killed")),
            field("signpostLabel", "Map label (1–3 characters)", true), COMMENT);
    private static final List<Field> AREA_FIELDS = List.of(
            choices("areaShape", "Shape",
                    new Choice("0", "Open circle"), new Choice("1", "Line down/right"),
                    new Choice("2", "Open ellipse"), new Choice("3", "Open triangle"),
                    new Choice("4", "Open box"), new Choice("5", "Filled circle"),
                    new Choice("6", "Line down/left"), new Choice("7", "Filled ellipse"),
                    new Choice("8", "Filled triangle"), new Choice("9", "Filled box")),
            areaColor(),
            field("areaLatitudeOffset", "Southward offset code (0–99)", true),
            field("areaLongitudeOffset", "Horizontal offset code (0–99)", true),
            field("areaCorridorMiles", "Corridor width on each side (miles, lines only)", false));
    private static final Field MIC_E_FIX = choices("micEFix", "GPS fix", new Choice("current", "Current"), new Choice("old", "Old"));
    private static final List<Field> MIC_E_FIELDS = List.of(micEStatus(), AMBIGUITY, COURSE, SPEED, ALTITUDE_METERS,
            field("locator", "Maidenhead locator (optional)", false), COMMENT);
    private static final List<Field> ULTIMETER_2000 = List.of(
            field("rawWindSpeed", "Wind speed (km/h)", false), field("rawWindDirection", "Wind direction (degrees)", false),
            field("rawTemperature", "Outdoor temperature (°F)", false), field("rawRain", "Total rain (inches)", false),
            field("rawPressure", "Barometric pressure (hPa)", false),
            field("rawHumidity", "Outdoor humidity (%)", false),
            field("rawDayOfYear", "Day of year (1–366)", false), field("rawMinuteOfDay", "Minute of day (0–1439)", false),
            field("rawRainToday", "Rain today (inches)", false), field("rawAverageWind", "Average wind (km/h)", false));
    private static final List<Field> ULTIMETER_II = List.of(
            field("rawWindDirection", "Wind direction (degrees)", true),
            field("rawTemperature", "Outdoor temperature (whole °F)", true),
            field("rawRainUpper", "Upper rain counter (tips)", true),
            field("rawRainLower", "Lower rain counter (tips)", true));

    static final List<Format> FORMATS = List.of(
            format("position", "POSITION", "Uncompressed", POSITION, List.of(OPTIONAL_TIME), UNCOMPRESSED,
                    BASE91_TELEMETRY, FREQUENCY),
            format("position-timed", "POSITION", "Uncompressed with timestamp", TIME, POSITION, UNCOMPRESSED,
                    BASE91_TELEMETRY, FREQUENCY),
            format("position-compressed", "POSITION", "Base-91 compressed", POSITION,
                    List.of(MESSAGING, OPTIONAL_TIME, COURSE, SPEED, ALTITUDE, COMMENT), BASE91_TELEMETRY, FREQUENCY),
            format("position-phg", "POSITION", "Power, height, gain and directivity (PHG)", POSITION, RADIO_POSITION,
                    List.of(POWER), ANTENNA),
            format("position-range", "POSITION", "Radio range (RNG)", POSITION, RADIO_POSITION, RADIO_RANGE),
            format("position-compressed-range", "POSITION", "Base-91 compressed radio range",
                    POSITION, RADIO_POSITION, RADIO_RANGE),
            format("position-dfs", "POSITION", "Omni direction-finding signal strength (DFS)", POSITION,
                    RADIO_POSITION, List.of(SIGNAL_STRENGTH), ANTENNA),
            format("position-bearing", "POSITION", "Direction-finding bearing and NRQ", POSITION.subList(0, 2),
                    RADIO_POSITION, List.of(COURSE, SPEED, field("bearing", "Bearing (degrees)", true),
                            field("dfHits", "Number of hits (0–9, 9 = manual)", true),
                            field("dfRangeCode", "Bearing range code (0–9, range = 2^code miles)", true),
                            field("dfQuality", "Bearing quality (0–9)", true))),
            format("mic-e", "POSITION", "Mic-E", POSITION, List.of(MIC_E_FIX), MIC_E_FIELDS, BASE91_TELEMETRY),
            format("mic-e-th-d7", "POSITION", "Mic-E Kenwood TH-D7", POSITION, List.of(MIC_E_FIX), MIC_E_FIELDS, BASE91_TELEMETRY),
            format("mic-e-tm-d700", "POSITION", "Mic-E Kenwood TM-D700 (current fix)", POSITION, MIC_E_FIELDS, BASE91_TELEMETRY),
            format("nmea-gga", "POSITION", "Raw NMEA GGA", POSITION.subList(0, 2),
                    List.of(NMEA_TIME, ALTITUDE_METERS, field("satellites", "Satellites used", false),
                            field("hdop", "Horizontal dilution of precision", false),
                            field("geoidMeters", "Geoid separation (meters)", false))),
            format("nmea-rmc", "POSITION", "Raw NMEA RMC", POSITION.subList(0, 2), NMEA_RMC),
            format("nmea-rmc-destination-symbol", "POSITION", "Raw NMEA RMC with destination symbol",
                    POSITION.subList(0, 2), NMEA_RMC, GPS_SYMBOL_ADDRESS),
            format("nmea-rmc-source-symbol", "POSITION", "Raw NMEA RMC with source SSID symbol",
                    POSITION.subList(0, 2), NMEA_RMC),
            format("position-symbol-precedence", "POSITION", "Position with conflicting address symbol",
                    POSITION, List.of(OPTIONAL_TIME), UNCOMPRESSED, GPS_SYMBOL_ADDRESS),
            format("nmea-gll", "POSITION", "Raw NMEA GLL", POSITION.subList(0, 2), List.of(NMEA_TIME)),
            format("maidenhead", "POSITION", "Legacy Maidenhead locator",
                    List.of(field("locator", "Grid locator (four or six characters)", true))),
            format("status", "STATUS", "Text status",
                    List.of(field("timestamp", "UTC timestamp (DDHHMMz or now) · optional", false)), STATUS_FIELDS),
            format("status-maidenhead", "STATUS", "Maidenhead status",
                    List.of(field("locator", "Grid locator (four or six characters)", true)),
                    POSITION.subList(2, 4), STATUS_FIELDS),
            format("object-live", "OBJECT", "Live, uncompressed", OBJECT_NAME, TIME, POSITION,
                    List.of(COMMENT), FREQUENCY, REPORT_EXTENSION, ANTENNA),
            format("object-killed", "OBJECT", "Killed, uncompressed", OBJECT_NAME, TIME, POSITION,
                    List.of(COMMENT), FREQUENCY, REPORT_EXTENSION, ANTENNA),
            format("object-compressed-live", "OBJECT", "Live, Base-91 compressed", OBJECT_NAME, TIME, POSITION,
                    List.of(COURSE, SPEED, ALTITUDE, COMMENT), FREQUENCY),
            format("object-compressed-killed", "OBJECT", "Killed, Base-91 compressed", OBJECT_NAME, TIME, POSITION,
                    List.of(COURSE, SPEED, ALTITUDE, COMMENT), FREQUENCY),
            format("object-area", "OBJECT", "Area Object", OBJECT_NAME, TIME, POSITION.subList(0, 2),
                    List.of(reportState("objectState", "Object state")), AREA_FIELDS, List.of(COMMENT)),
            format("item-live", "ITEM", "Live, uncompressed", ITEM_NAME, POSITION, List.of(COMMENT), REPORT_EXTENSION, ANTENNA),
            format("item-killed", "ITEM", "Killed, uncompressed", ITEM_NAME, POSITION, List.of(COMMENT), REPORT_EXTENSION, ANTENNA),
            format("item-compressed-live", "ITEM", "Live, Base-91 compressed", ITEM_NAME, POSITION,
                    List.of(COURSE, SPEED, ALTITUDE, COMMENT)),
            format("item-compressed-killed", "ITEM", "Killed, Base-91 compressed", ITEM_NAME, POSITION,
                    List.of(COURSE, SPEED, ALTITUDE, COMMENT)),
            format("object-signpost", "OBJECT", "Signpost", OBJECT_NAME, TIME, POSITION.subList(0, 2), SIGNPOST),
            format("item-signpost", "ITEM", "Signpost", ITEM_NAME, POSITION.subList(0, 2), SIGNPOST),
            format("item-area", "ITEM", "Area Item", ITEM_NAME, POSITION.subList(0, 2),
                    List.of(reportState("itemState", "Item state")), AREA_FIELDS, List.of(COMMENT)),
            format("message", "MESSAGE", "Unnumbered message", messageFields(false, false)),
            format("message-numbered", "MESSAGE", "Classic numbered message", messageFields(true, false)),
            format("message-reply-ack", "MESSAGE", "Reply-ACK message", messageFields(true, true)),
            format("ack", "MESSAGE", "Standalone ACK", responseFields()),
            format("rej", "MESSAGE", "Standalone REJ", responseFields()),
            format("bulletin", "BULLETIN", "General bulletin", List.of(BULLETIN_ID, BULLETIN_TEXT)),
            format("bulletin-group", "BULLETIN", "Group bulletin", List.of(BULLETIN_ID,
                    field("bulletinGroup", "Group name (1–5 letters, digits, or hyphens)", true), BULLETIN_TEXT)),
            format("bulletin-announcement", "BULLETIN", "Announcement", List.of(
                    field("announcementId", "Announcement letter (A–Z)", true),
                    field("text", "Announcement text", true))),
            format("bulletin-nws", "BULLETIN", "NWS weather warning", NWS_HEADER,
                    List.of(field("nwsAreas", "Affected counties or zone codes", true), NWS_REFERENCE)),
            format("bulletin-nws-compressed", "BULLETIN", "NWS warning with compressed zones", NWS_HEADER,
                    List.of(field("nwsAreas", "Zone or county codes and ranges (e.g. COZ091, KSZ027>029)", true), NWS_REFERENCE)),
            format("telemetry-report", "TELEMETRY", "Fixed-width report (T#)",
                    List.of(value("telemetrySequence", "Sequence number (0–999)", "0", true), COMMENT),
                    telemetryChannels("report")),
            format("telemetry-mic", "TELEMETRY", "Legacy MIC report",
                    List.of(choices("micSeparator", "Comma after MIC", new Choice("false", "No"),
                            new Choice("true", "Yes")), COMMENT), telemetryChannels("report")),
            format("telemetry-decimal", "TELEMETRY", "Variable-width decimal report",
                    List.of(value("telemetrySequence", "Sequence number (0–999)", "0", true), COMMENT),
                    telemetryChannels("report")),
            format("telemetry-parm", "TELEMETRY", "Parameter names (PARM.)",
                    TELEMETRY_ADDRESSEE, telemetryChannels("names")),
            format("telemetry-unit", "TELEMETRY", "Units and labels (UNIT.)",
                    TELEMETRY_ADDRESSEE, telemetryChannels("units")),
            format("telemetry-eqns", "TELEMETRY", "Scaling coefficients (EQNS.)",
                    TELEMETRY_ADDRESSEE, telemetryCoefficients()),
            format("telemetry-bits", "TELEMETRY", "Bit sense and project title (BITS.)",
                    TELEMETRY_ADDRESSEE, List.of(field("projectTitle", "Project title (up to 23 characters)", false)),
                    telemetryChannels("bits")),
            format("user-defined", "USER_DEFINED", "User-Defined data",
                    List.of(value("userId", "User ID (one character, { for experimental)", "{", true),
                            field("userPacketType", "User-defined packet type (one character)", true),
                            choices("dataEncoding", "Data encoding", new Choice("ascii", "Printable ASCII"),
                                    new Choice("base64", "Binary (Base64)")),
                            field("userData", "Data (up to 253 bytes)", false))),
            format("third-party", "THIRD_PARTY", "Encapsulated APRS packet",
                    List.of(field("innerSource", "Inner source (blank uses the saved inner station)", false),
                            choices("innerPathMode", "Inner path mode", new Choice("gateway", "IGate to RF"),
                                    new Choice("fixture", "Use fixture path"), new Choice("custom", "Custom path")),
                            field("innerPath", "Custom inner path (blank omits the path)", false))),
            format("query-directed", "QUERY", "Directed query",
                    List.of(field("addressee", "Station to query", true),
                            choices("queryType", "Query", new Choice("APRSP", "APRSP · Position"),
                                    new Choice("APRSS", "APRSS · Status"), new Choice("APRSO", "APRSO · Objects"),
                                    new Choice("PING?", "PING? · Route trace"), new Choice("APRST", "APRST · Route trace"),
                                    new Choice("APRSD", "APRSD · Stations heard directly"),
                                    new Choice("APRSH", "APRSH · Heard history for a station"),
                                    new Choice("APRSM", "APRSM · Outstanding messages")),
                            field("heardCallsign", "Heard station callsign (APRSH only)", false))),
            format("query-general", "QUERY", "General query",
                    List.of(choices("queryType", "Query", new Choice("IGATE", "IGATE · Internet gateways"),
                            new Choice("WX", "WX · Weather stations"), new Choice("APRS", "APRS · All stations")))),
            format("station-capabilities", "CAPABILITIES", "Station capabilities",
                    List.of(choices("igate", "IGate capability", new Choice("true", "Include IGATE"),
                                    new Choice("false", "Omit IGATE")),
                            field("msgCount", "Messages transmitted", false),
                            field("locCount", "Local stations", false),
                            field("otherCapabilities", "Additional capabilities (comma-separated TOKEN or TOKEN=VALUE)", false))),
            format("weather", "WEATHER", "Uncompressed position with weather", POSITION.subList(0, 3),
                    List.of(MESSAGING, OPTIONAL_TIME), wind("knots"), WEATHER_READINGS),
            format("weather-compressed", "WEATHER", "Base-91 compressed weather", POSITION.subList(0, 3),
                    List.of(MESSAGING, OPTIONAL_TIME), wind("knots"), WEATHER_READINGS),
            format("weather-object", "WEATHER", "Weather Object", OBJECT_NAME, TIME, POSITION.subList(0, 3),
                    wind("knots"), WEATHER_READINGS),
            format("weather-object-compressed", "WEATHER", "Base-91 compressed Weather Object",
                    OBJECT_NAME, TIME, POSITION.subList(0, 3), wind("knots"), WEATHER_READINGS),
            format("weather-positionless", "WEATHER", "Positionless weather",
                    List.of(value("weatherTime", "UTC report time (MMDDHHMM or now)", "now", true)),
                    wind("mph"), WEATHER_READINGS),
            format("weather-storm", "WEATHER", "Storm Object", OBJECT_NAME, TIME, POSITION.subList(0, 2),
                    List.of(choices("stormType", "Storm type", new Choice("TD", "Tropical depression"),
                                    new Choice("TS", "Tropical storm"), new Choice("HC", "Hurricane")),
                            choices("stormPosition", "Storm position", new Choice("current", "Current"),
                                    new Choice("predicted", "Predicted")),
                            field("stormDirection", "Track direction (degrees)", true),
                            field("stormSpeed", "Track speed (knots)", true),
                            field("stormWind", "Sustained wind (knots)", true),
                            field("stormGust", "Peak wind gust (knots)", true),
                            field("stormPressure", "Central pressure (millibars)", true),
                            field("hurricaneRadius", "Hurricane wind radius (nautical miles)", true),
                            field("tropicalRadius", "Tropical storm wind radius (nautical miles)", true),
                            field("galeRadius", "50-knot wind radius (nautical miles)", false))),
            format("weather-raw", "WEATHER", "Legacy raw weather sample",
                    List.of(choices("rawWeatherSample", "Weather station sample",
                            new Choice("ultimeter-packet", "Ultimeter 2000 sample (!!)"),
                            new Choice("ultimeter-logging", "Ultimeter 2000 sample ($ULTW)"),
                            new Choice("peet-u2-hash", "Peet Bros U-II (#)"),
                            new Choice("peet-u2-star", "Peet Bros U-II (*)")))),
            format("weather-ultimeter-logging", "WEATHER", "Ultimeter 2000 data logging (!!)", ULTIMETER_2000, List.of(
                    field("rawIndoorTemperature", "Indoor temperature (°F)", false),
                    field("rawIndoorHumidity", "Indoor humidity (%)", false))),
            format("weather-ultimeter-packet", "WEATHER", "Ultimeter 2000 packet mode ($ULTW)", ULTIMETER_2000, List.of(
                    field("rawPressureDelta", "Three-hour pressure change (hPa)", false),
                    field("rawPressureCorrectionLow", "Pressure correction low word (0–65535)", false),
                    field("rawPressureCorrectionHigh", "Pressure correction high word (0–65535)", false))),
            format("weather-ultimeter-ii-mph", "WEATHER", "Ultimeter II imperial (*)", ULTIMETER_II,
                    List.of(field("rawWindSpeed", "Wind speed (whole mph)", true))),
            format("weather-ultimeter-ii-kph", "WEATHER", "Ultimeter II metric (#)", ULTIMETER_II,
                    List.of(field("rawWindSpeed", "Wind speed (whole km/h)", true))));

    private PacketFormats() {}

    private static Field field(String key, String label, boolean required) {
        return value(key, label, "", required);
    }

    private static Field value(String key, String label, String initial, boolean required) {
        return new Field(key, label, required, STATION_FIELDS.contains(key), initial, List.of());
    }

    private static Field choices(String key, String label, Choice... choices) {
        return new Field(key, label, true, false, choices[0].value(), List.of(choices));
    }

    private static Field reportState(String key, String label) {
        return choices(key, label, new Choice("live", "Live"), new Choice("killed", "Killed"));
    }

    private static Field radioChoices(String key, String label, String units, java.util.function.IntUnaryOperator value) {
        var options = new ArrayList<Choice>();
        for (int code = 0; code <= 9; code++) {
            if (key.equals("antennaDirection") && code == 9) break;
            String number = Integer.toString(value.applyAsInt(code));
            String description = key.equals("antennaDirection") && code == 0 ? "Omnidirectional" : number + units;
            options.add(new Choice(number, description));
        }
        return choices(key, label, options.toArray(Choice[]::new));
    }

    private static Field areaColor() {
        var options = new ArrayList<Choice>();
        List<String> colors = List.of("Black", "Blue", "Green", "Cyan", "Red", "Violet", "Yellow", "Gray");
        for (int code = 0; code < 16; code++) {
            String wire = code < 10 ? "/" + code : Integer.toString(code);
            String intensity = code < 8 ? "high" : "low";
            options.add(new Choice(wire, colors.get(code % 8) + " (" + intensity + " intensity)"));
        }
        return choices("areaColor", "Color", options.toArray(Choice[]::new));
    }

    private static Field headingField() {
        var options = new ArrayList<>(List.of(new Choice("", "None")));
        for (int heading = 0; heading < 360; heading += 10) {
            options.add(new Choice(Integer.toString(heading), heading + "°"));
        }
        return new Field("beamHeading", "Beam heading", false, false, "", List.copyOf(options));
    }

    private static Field powerField() {
        var options = new ArrayList<>(List.of(new Choice("", "None")));
        for (int watts : STATUS_POWER_WATTS) {
            options.add(new Choice(Integer.toString(watts), watts + " W"));
        }
        return new Field("beamErp", "Effective radiated power", false, false, "", List.copyOf(options));
    }

    private static List<Field> wind(String units) {
        return List.of(field("windDirection", "Wind direction (degrees)", false),
                field("windSpeed", "Sustained wind (" + units + ")", false));
    }

    private static List<Field> telemetryChannels(String mode) {
        var fields = new ArrayList<Field>();
        boolean optional = mode.equals("base91");
        if (optional) {
            fields.add(field("telemetrySequence", "Sequence number (0–8280)", false));
        }
        if (!mode.equals("bits")) {
            for (int channel = 1; channel <= 5; channel++) {
                String label = "A" + channel;
                fields.add(switch (mode) {
                    case "names" -> field("analog" + channel, label + " name", false);
                    case "units" -> field("analog" + channel, label + " unit", false);
                    default -> value("analog" + channel, label + " reading", optional ? "" : "0", !optional);
                });
            }
        }
        for (int channel = 1; channel <= 8; channel++) {
            String key = "digital" + channel;
            String label = "B" + channel;
            fields.add(switch (mode) {
                case "names" -> field(key, label + " name", false);
                case "units" -> field(key, label + " label", false);
                case "bits" -> choices(key, label + " bit sense", new Choice("1", "Active-high (1)"),
                        new Choice("0", "Active-low (0)"));
                case "base91" -> new Field(key, label + " bit", false, false, "",
                        List.of(new Choice("", "Omit"), new Choice("0", "0"), new Choice("1", "1")));
                default -> choices(key, label + " bit", new Choice("0", "0"), new Choice("1", "1"));
            });
        }
        return List.copyOf(fields);
    }

    private static List<Field> telemetryCoefficients() {
        var fields = new ArrayList<Field>();
        for (int channel = 1; channel <= 5; channel++) {
            for (String coefficient : List.of("a", "b", "c")) {
                fields.add(value(coefficient + channel, "A" + channel + " · " + coefficient,
                        coefficient.equals("b") ? "1" : "0", false));
            }
        }
        return List.copyOf(fields);
    }

    private static Field micEStatus() {
        return choices("micEStatus", "Mic-E status", new Choice("off-duty", "Off Duty"),
                new Choice("en-route", "En Route"), new Choice("in-service", "In Service"),
                new Choice("returning", "Returning"), new Choice("committed", "Committed"),
                new Choice("special", "Special"), new Choice("priority", "Priority"),
                new Choice("emergency", "Emergency"), new Choice("custom-0", "Custom 0"),
                new Choice("custom-1", "Custom 1"), new Choice("custom-2", "Custom 2"),
                new Choice("custom-3", "Custom 3"), new Choice("custom-4", "Custom 4"),
                new Choice("custom-5", "Custom 5"), new Choice("custom-6", "Custom 6"));
    }

    private static List<Field> responseFields() {
        return List.of(field("addressee", "Addressee", true), field("messageId", "Message ID", true));
    }

    private static List<Field> messageFields(boolean numbered, boolean replyAck) {
        var fields = new ArrayList<>(List.of(field("addressee", "Addressee", true), field("text", "Message text", true)));
        if (numbered) {
            fields.add(field("messageId", replyAck ? "Message ID (two characters)" : "Message ID (1–5 characters)", true));
        }
        if (replyAck) {
            fields.add(field("ackId", "Earlier message ID to acknowledge (two characters)", false));
        }
        return fields;
    }

    @SafeVarargs
    private static Format format(String id, String type, String label, List<Field>... groups) {
        var fields = new ArrayList<Field>();
        for (List<Field> group : groups) {
            fields.addAll(group);
        }
        boolean generatedDestination = id.startsWith("mic-e") || switch (id) {
            case "nmea-rmc-destination-symbol", "nmea-rmc-source-symbol", "position-symbol-precedence" -> true;
            default -> false;
        };
        return new Format(id, 1, type, label, List.copyOf(fields), generatedDestination);
    }

    static String generatedDestination(Format format, Map<String, String> fields) {
        return switch (format.id()) {
            case "nmea-rmc-destination-symbol", "position-symbol-precedence" -> PositionFormats.gpsDestination(fields);
            case "nmea-rmc-source-symbol" -> "APRS";
            default -> PositionFormats.micEDestination(fields);
        };
    }

    static Format get(String id, Integer version) {
        if (!Integer.valueOf(1).equals(version)) {
            throw bad("Unsupported packet format version");
        }
        return FORMATS.stream().filter(format -> format.id().equals(id)).findFirst()
                .orElseThrow(() -> bad("Unknown packet format: " + id));
    }

    static String render(Format format, Map<String, String> fields, Instant now) {
        fields = withFrequencyComment(fields);
        return switch (format.id()) {
            case "position", "position-timed", "position-compressed", "position-symbol-precedence" ->
                    PositionFormats.position(format.id(), fields, now);
            case "position-phg", "position-range", "position-compressed-range", "position-dfs", "position-bearing" ->
                    PositionFormats.radioPosition(format.id(), fields, now);
            case "mic-e", "mic-e-th-d7", "mic-e-tm-d700" -> PositionFormats.micE(format.id(), fields);
            case "nmea-gga", "nmea-rmc", "nmea-gll" -> PositionFormats.nmea(format.id(), fields, now);
            case "nmea-rmc-destination-symbol", "nmea-rmc-source-symbol" -> PositionFormats.nmea("nmea-rmc", fields, now);
            case "maidenhead" -> PositionFormats.maidenhead(fields);
            case "status", "status-maidenhead" -> status(format.id(), fields, now);
            case "query-directed" -> directedQuery(fields);
            case "query-general" -> "?" + pattern(fields.get("queryType"), "IGATE|WX|APRS", "General query") + "?";
            case "station-capabilities" -> ResponsePackets.renderCapabilities(fields);
            case "telemetry-report", "telemetry-mic", "telemetry-decimal" -> TelemetryFormats.report(format.id(), fields);
            case "telemetry-parm", "telemetry-unit", "telemetry-eqns", "telemetry-bits" ->
                    TelemetryFormats.metadataMessage(format.id(), fields);
            case "object-live", "object-killed" -> objectPrefix(fields, now, format.id().equals("object-live"))
                    + uncompressedReport(fields);
            case "object-compressed-live", "object-compressed-killed" ->
                    objectPrefix(fields, now, format.id().equals("object-compressed-live"))
                            + PositionFormats.compressed(fields, 43);
            case "object-area" -> objectPrefix(fields, now, live(fields, "objectState")) + areaReport(fields);
            case "item-area" -> itemPrefix(fields, live(fields, "itemState")) + areaReport(fields);
            case "item-live", "item-killed" -> itemPrefix(fields, format.id().equals("item-live"))
                    + uncompressedReport(fields);
            case "item-compressed-live", "item-compressed-killed" ->
                    itemPrefix(fields, format.id().equals("item-compressed-live")) + PositionFormats.compressed(fields, 43);
            case "object-signpost", "item-signpost" -> signpost(format.id(), fields, now);
            case "message", "message-numbered", "message-reply-ack" -> message(format.id(), fields);
            case "ack", "rej" -> addressee(fields.get("addressee")) + format.id()
                    + pattern(fields.get("messageId"), "[A-Za-z0-9]{1,5}", "Message ID");
            case "bulletin" -> addressee("BLN" + pattern(fields.get("bulletinId"), "[0-9]", "Bulletin number"))
                    + text(fields, "text", 67, true);
            case "bulletin-group" -> addressee("BLN" + pattern(fields.get("bulletinId"), "[0-9]", "Bulletin number")
                    + pattern(fields.get("bulletinGroup"), "[A-Za-z0-9-]{1,5}", "Bulletin group name"))
                    + pattern(fields.get("text"), "[ -~&&[^|~]]{1,67}", "Bulletin text (1–67 characters, excluding | and ~)");
            case "bulletin-announcement" ->
                    addressee("BLN" + pattern(fields.get("announcementId"), "[A-Z]", "Announcement letter"))
                            + pattern(fields.get("text"), "[ -~&&[^|~]]{1,67}",
                                    "Announcement text (1–67 characters, excluding | and ~)");
            case "bulletin-nws", "bulletin-nws-compressed" ->
                    nwsWarning(fields, now, format.id().equals("bulletin-nws-compressed"));
            case "weather", "weather-compressed", "weather-object", "weather-object-compressed",
                    "weather-positionless", "weather-storm", "weather-raw", "weather-ultimeter-logging", "weather-ultimeter-packet",
                    "weather-ultimeter-ii-mph", "weather-ultimeter-ii-kph" -> WeatherFormats.render(format.id(), fields, now);
            default -> throw bad("Unsupported packet format");
        };
    }

    private static String uncompressedReport(Map<String, String> fields) {
        String extension = PositionFormats.reportExtension(fields);
        return position(fields) + extension + text(fields, "comment", 43 - extension.length(), false);
    }

    private static String directedQuery(Map<String, String> fields) {
        String query = pattern(fields.get("queryType"), "APRS[PSOTDHM]|PING\\?", "Directed query");
        String heard = fields.getOrDefault("heardCallsign", "");
        if (query.equals("APRSH")) {
            heard = " %-9s".formatted(pattern(heard, "[A-Z0-9]{1,6}(?:-[0-9]{1,2})?", "Heard station callsign"));
        } else if (!heard.isEmpty()) {
            throw bad("Only APRSH accepts a heard station callsign");
        }
        return addressee(fields.get("addressee")) + "?" + query + heard;
    }

    private static String objectPrefix(Map<String, String> fields, Instant now, boolean live) {
        return ";" + "%-9s".formatted(text(fields, "objectName", 9, true))
                + (live ? "*" : "_") + timestamp(fields.get("timestamp"), now);
    }

    private static String itemPrefix(Map<String, String> fields, boolean live) {
        return ")" + pattern(fields.get("itemName"), "[ -~&&[^!_]]{3,9}",
                "Item name (3–9 characters, excluding ! and _)") + (live ? "!" : "_");
    }

    private static String signpost(String id, Map<String, String> fields, Instant now) {
        boolean live = pattern(fields.get("reportState"), "live|killed", "Report state").equals("live");
        String prefix = id.equals("object-signpost") ? objectPrefix(fields, now, live) : itemPrefix(fields, live);
        String label = pattern(fields.get("signpostLabel"), "[!-~&&[^{}]]{1,3}", "Signpost label (1–3 characters)");
        return prefix + coordinate(fields.get("latitude"), true) + "\\"
                + coordinate(fields.get("longitude"), false) + "m{" + label + "}"
                + text(fields, "comment", 41 - label.length(), false);
    }

    private static String nwsWarning(Map<String, String> fields, Instant now, boolean compressed) {
        String category = pattern(fields.get("nwsCategory"), "[A-Z0-9]{1,5}", "NWS category");
        String expiry = timestamp(pattern(fields.get("nwsExpiry"), "now|[0-9]{6}z", "NWS expiration"), now);
        String advisory = pattern(fields.get("nwsAdvisory"), "[ -~&&[^,{}|~]]{1,67}", "NWS advisory type");
        String areas = pattern(fields.get("nwsAreas"), compressed ? "[ -~&&[^{}|~]]{1,512}" : "[ -~&&[^{}|~]]{1,67}",
                "NWS affected areas");
        if (compressed) areas = compressedZones(areas);
        String reference = fields.getOrDefault("nwsReference", "");
        String body = expiry + "," + advisory + "," + areas;
        if (!reference.isEmpty()) {
            body += "{" + pattern(reference, "[A-Za-z0-9]{1,5}", "NWS reference ID");
        }
        String target = compressed ? "NWS_" + category : "NWS-" + category;
        return ":%-9s:".formatted(target) + pattern(body, "[ -~]{1,67}", "NWS warning text (maximum 67 characters)");
    }

    private static String compressedZones(String areas) {
        var segments = new ArrayList<String>();
        String prefix = "";
        for (String entry : areas.split("[,-]", -1)) {
            var zone = NWS_ZONE.matcher(entry.strip());
            if (!zone.matches() || (zone.group(1) == null && prefix.isEmpty())) {
                throw bad("Enter a zone or county code before its numbers and ranges");
            }
            String nextPrefix = zone.group(1) == null ? prefix : zone.group(1);
            int start = Integer.parseInt(zone.group(2));
            String range = Integer.toString(start);
            if (zone.group(3) != null) {
                int end = Integer.parseInt(zone.group(3));
                if (end < start) throw bad("NWS zone ranges must be in ascending order");
                range += ">" + end;
            }
            segments.add((nextPrefix.equals(prefix) ? "" : nextPrefix) + range);
            prefix = nextPrefix;
        }
        return String.join("-", segments);
    }

    private static Map<String, String> withFrequencyComment(Map<String, String> fields) {
        String frequency = fields.getOrDefault("frequencyMHz", "");
        String tone = fields.getOrDefault("toneHz", "");
        String offset = fields.getOrDefault("offsetKHz", "");
        if (frequency.isEmpty()) {
            if (!tone.isEmpty() || !offset.isEmpty()) {
                throw bad("Provide a frequency when specifying a tone or offset");
            }
            return fields;
        }
        BigDecimal mhz = new BigDecimal(pattern(frequency, "[0-9]{1,3}(?:\\.[0-9]{1,3})?", "Frequency (MHz)"));
        if (mhz.signum() <= 0) throw bad("Frequency must be positive");
        var comment = new StringBuilder(String.format(Locale.ROOT, "%07.3fMHz", mhz));
        if (!tone.isEmpty()) {
            if (tone.equalsIgnoreCase("off")) {
                comment.append(" Toff");
            } else {
                BigDecimal hz = new BigDecimal(pattern(tone, "[0-9]{2,3}(?:\\.[0-9])?", "CTCSS tone (Hz or off)"));
                if (hz.compareTo(new BigDecimal("67")) < 0 || hz.compareTo(new BigDecimal("254.1")) > 0) {
                    throw bad("CTCSS tone must be between 67 and 254.1 Hz");
                }
                comment.append(String.format(Locale.ROOT, " T%03d", hz.intValue()));
            }
        }
        if (!offset.isEmpty()) {
            int khz = Integer.parseInt(pattern(offset, "[+-]?[0-9]{1,4}", "Repeater offset (kHz)"));
            if (khz % 10 != 0 || Math.abs(khz) > 9900) {
                throw bad("Repeater offset must be in 10 kHz increments and within ±9900 kHz");
            }
            comment.append(String.format(Locale.ROOT, " %c%03d", khz > 0 ? '+' : '-', Math.abs(khz / 10)));
        }
        String trailing = fields.getOrDefault("comment", "");
        if (!trailing.isEmpty()) comment.append(' ').append(trailing);
        var resolved = new HashMap<>(fields);
        resolved.put("comment", comment.toString());
        return resolved;
    }

    private static boolean live(Map<String, String> fields, String key) {
        return pattern(fields.get(key), "live|killed", "Report state").equals("live");
    }

    private static String areaReport(Map<String, String> fields) {
        String shape = pattern(fields.get("areaShape"), "[0-9]", "Area shape");
        String color = pattern(fields.get("areaColor"), "/[0-9]|1[0-5]", "Area color");
        String south = areaOffset(fields.get("areaLatitudeOffset"), "Southward offset code");
        String horizontal = areaOffset(fields.get("areaLongitudeOffset"), "Horizontal offset code");
        String corridor = fields.getOrDefault("areaCorridorMiles", "");
        if (!corridor.isEmpty()) {
            if (!shape.equals("1") && !shape.equals("6")) {
                throw bad("Only area lines can have a corridor");
            }
            corridor = "{" + pattern(corridor, "[0-9]{1,3}", "Corridor width (0–999 miles)") + "}";
        }
        return coordinate(fields.get("latitude"), true) + "\\"
                + coordinate(fields.get("longitude"), false) + "l"
                + shape + south + color + horizontal
                + corridor + text(fields, "comment", 36 - corridor.length(), false);
    }

    private static String areaOffset(String value, String label) {
        int offset = Integer.parseInt(pattern(value, "[0-9]{1,2}", label + " (0–99)"));
        return String.format(Locale.ROOT, "%02d", offset);
    }

    private static String status(String id, Map<String, String> fields, Instant now) {
        String body = fields.getOrDefault("statusText", "");
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(body)
                || body.codePoints().anyMatch(code -> Character.isISOControl(code) || code == 0x2028 || code == 0x2029)) {
            throw bad("Status text must be a single line of printable text");
        }
        String suffix = statusBeam(fields);
        String prefix;
        if (id.equals("status-maidenhead")) {
            prefix = PositionFormats.locator(fields) + pattern(fields.get("symbolTable"), "[/\\\\0-9A-Z]", "Symbol table")
                    + pattern(fields.get("symbol"), "[!-~]", "Symbol");
            if (!body.isEmpty() || !suffix.isEmpty()) {
                prefix += " ";
            }
        } else {
            String time = fields.getOrDefault("timestamp", "");
            prefix = time.isEmpty() ? "" : pattern(timestamp(time, now), "[0-9]{6}z", "UTC status timestamp");
        }
        int limit = 62 - prefix.length() - suffix.length();
        if (body.getBytes(StandardCharsets.UTF_8).length > limit) {
            throw bad("Status text allows at most " + limit + " UTF-8 bytes with these settings");
        }
        return ">" + prefix + body + suffix;
    }

    private static String statusBeam(Map<String, String> fields) {
        String heading = fields.getOrDefault("beamHeading", "");
        String power = fields.getOrDefault("beamErp", "");
        if (heading.isEmpty() && power.isEmpty()) {
            return "";
        }
        int degrees = Integer.parseInt(pattern(heading, "0|[1-9]0|[12][0-9]0|3[0-5]0", "Beam heading"));
        int watts = Integer.parseInt(pattern(power, "[0-9]{1,4}", "Effective radiated power"));
        int index = Arrays.binarySearch(STATUS_POWER_WATTS, watts);
        if (index < 0) {
            throw bad("Choose an APRS effective radiated power value");
        }
        int headingCode = degrees / 10;
        char beamCode = (char) (headingCode < 10 ? '0' + headingCode : 'A' + headingCode - 10);
        // The ERP codes run consecutively from ASCII '1' through 'K'.
        return "^" + beamCode + (char) ('1' + index);
    }

    static byte[] userDefined(Map<String, String> fields) {
        String userId = pattern(fields.get("userId"), "[ -~]", "User ID");
        String packetType = pattern(fields.get("userPacketType"), "[ -~]", "User-defined packet type");
        String encoding = fields.getOrDefault("dataEncoding", "ascii");
        String value = fields.getOrDefault("userData", "");
        byte[] data;
        if (encoding.equals("ascii")) {
            data = text(fields, "userData", 253, false).getBytes(StandardCharsets.US_ASCII);
        } else if (encoding.equals("base64")) {
            try {
                data = Base64.getDecoder().decode(value);
            } catch (IllegalArgumentException error) {
                throw bad("Invalid Base64 user-defined data");
            }
        } else {
            throw bad("Choose ASCII or Base64 for user-defined data");
        }
        if (data.length > 253) {
            throw bad("User-defined data must be at most 253 bytes");
        }
        byte[] header = ("{" + userId + packetType).getBytes(StandardCharsets.US_ASCII);
        byte[] payload = Arrays.copyOf(header, header.length + data.length);
        System.arraycopy(data, 0, payload, header.length, data.length);
        return payload;
    }

    private static String message(String format, Map<String, String> fields) {
        String body = text(fields, "text", 67, true);
        if (body.matches(".*[{|~].*")) {
            throw bad("Message text contains a reserved delimiter");
        }
        String prefix = addressee(fields.get("addressee")) + body;
        return switch (format) {
            case "message-numbered" -> prefix + "{" + pattern(fields.get("messageId"), "[A-Za-z0-9]{1,5}", "Message ID");
            case "message-reply-ack" -> prefix + "{" + pattern(fields.get("messageId"), "[A-Za-z0-9]{2}", "Message ID")
                    + "}" + (fields.getOrDefault("ackId", "").isEmpty() ? ""
                    : pattern(fields.get("ackId"), "[A-Za-z0-9]{2}", "Earlier message ID"));
            default -> prefix;
        };
    }

    static String addressee(String value) {
        return ":%-9s:".formatted(pattern(value, "[A-Za-z0-9-]{1,9}", "Addressee"));
    }

    private static String position(Map<String, String> fields) {
        return coordinate(fields.get("latitude"), true)
                + pattern(fields.get("symbolTable"), "[/\\\\0-9A-Z]", "Symbol table")
                + coordinate(fields.get("longitude"), false)
                + pattern(fields.get("symbol"), "[!-~]", "Symbol");
    }

    static String coordinate(String value, boolean latitude) {
        BigDecimal decimal = decimalCoordinate(value, latitude);
        int units = decimal.abs().multiply(BigDecimal.valueOf(6000)).setScale(0, RoundingMode.HALF_UP).intValueExact();
        int minutes = units % 6000;
        char direction = latitude ? (decimal.signum() < 0 ? 'S' : 'N') : (decimal.signum() < 0 ? 'W' : 'E');
        return String.format(Locale.ROOT, latitude ? "%02d%02d.%02d%c" : "%03d%02d.%02d%c",
                units / 6000, minutes / 100, minutes % 100, direction);
    }

    static BigDecimal decimalCoordinate(String value, boolean latitude) {
        int limit = latitude ? 90 : 180;
        String axis = latitude ? "Latitude" : "Longitude";
        BigDecimal decimal;
        try {
            decimal = new BigDecimal(pattern(value, "[+-]?[0-9]{1,3}(?:\\.[0-9]{1,12})?", axis));
        } catch (NumberFormatException error) {
            throw bad("Invalid " + axis.toLowerCase(Locale.ROOT));
        }
        if (decimal.abs().compareTo(BigDecimal.valueOf(limit)) > 0) {
            throw bad(axis + " is outside ±" + limit);
        }
        return decimal;
    }

    static String timestamp(String value, Instant now) {
        if ("now".equals(value)) {
            return UTC_TIMESTAMP.format(now);
        }
        String result = pattern(value, "[0-9]{6}[zh/]", "Timestamp");
        int first = Integer.parseInt(result.substring(0, 2));
        int second = Integer.parseInt(result.substring(2, 4));
        int third = Integer.parseInt(result.substring(4, 6));
        if (result.endsWith("h") ? first > 23 || second > 59 || third > 59
                : first < 1 || first > 31 || second > 23 || third > 59) {
            throw bad("Timestamp component is out of range");
        }
        return result;
    }

    static String text(Map<String, String> fields, String key, int max, boolean required) {
        return pattern(fields.getOrDefault(key, ""), "[ -~]{" + (required ? 1 : 0) + "," + max + "}", key);
    }

    static String pattern(String value, String regex, String label) {
        if (value == null || !value.matches(regex)) {
            throw bad("Invalid or missing " + label);
        }
        return value;
    }
}
