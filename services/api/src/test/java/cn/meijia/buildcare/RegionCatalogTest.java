package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RegionCatalogTest {
    private final RegionCatalog regions = new RegionCatalog();
    private RegionCatalog.RegionInput input(String province, String city, String district) {
        return new RegionCatalog.RegionInput(regions.tree().dataVersion(), province, city, district, null, null, null, false, false);
    }
    private Map<String, RegionCatalog.RegionNode> nodes() {
        Map<String, RegionCatalog.RegionNode> result = new HashMap<>();
        for (var p : regions.tree().provinces()) { result.put(p.code(), p);
            for (var c : p.children()) { result.put(c.code(), c); for (var a : c.children()) result.put(a.code(), a); }
        }
        return result;
    }
    private byte[] resource(String name) throws Exception {
        try (var in = getClass().getResourceAsStream("/regions/" + name)) { assertNotNull(in); return in.readAllBytes(); }
    }
    @Test void allNationalNodesAreOfflineVersionedSixDigitUniqueAndImmutable() {
        var all = nodes();
        assertEquals("cn-f07cd1de-20261207-r1", regions.tree().dataVersion());
        assertEquals(34, regions.tree().provinces().size());
        assertEquals(355, all.values().stream().filter(x -> x.level().equals("CITY")).count());
        assertEquals(3241, all.values().stream().filter(x -> x.level().equals("DISTRICT")).count());
        assertEquals(3630, all.size());
        assertTrue(all.keySet().stream().allMatch(x -> x.matches("[0-9]{6}")));
        assertThrows(UnsupportedOperationException.class, () -> regions.tree().provinces().clear());
        assertThrows(UnsupportedOperationException.class, () -> regions.tree().provinces().get(0).children().clear());
    }
    @Test void sourceAndDerivedHashesAndEveryCountyAreTraceable() throws Exception {
        var gson = new Gson();
        JsonObject provenance = gson.fromJson(new String(resource("provenance.json"), StandardCharsets.UTF_8), JsonObject.class);
        assertEquals("f07cd1def5f88049ef218d5fb13dfd1fd563ac3b", provenance.get("upstreamCommit").getAsString());
        assertEquals("MIT", provenance.get("license").getAsString());
        for (String name : List.of("china-regions.json", "upstream-all.min.json", "LICENSE.chinese_regions.txt", "UPSTREAM-README.md")) {
            byte[] bytes = resource(name);
            assertEquals(provenance.getAsJsonObject("files").getAsJsonObject(name).get("sha256").getAsString(),
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), name);
        }
        JsonObject source = gson.fromJson(new String(resource("upstream-all.min.json"), StandardCharsets.UTF_8), JsonObject.class);
        var index = nodes();
        for (var row : source.getAsJsonArray("county")) {
            var county = row.getAsJsonObject();
            assertEquals(county.get("name").getAsString(), index.get(county.get("code").getAsString()).name());
        }
        assertTrue(new String(resource("LICENSE.chinese_regions.txt"), StandardCharsets.UTF_8).contains("Kamas"));
    }
    @Test void zunyiHasExactlyFourteenCorrectCodesAndFullAutonomousCountyNames() {
        var expected = Map.ofEntries(Map.entry("520302", "红花岗区"), Map.entry("520303", "汇川区"), Map.entry("520304", "播州区"),
                Map.entry("520322", "桐梓县"), Map.entry("520323", "绥阳县"), Map.entry("520324", "正安县"),
                Map.entry("520325", "道真仡佬族苗族自治县"), Map.entry("520326", "务川仡佬族苗族自治县"),
                Map.entry("520327", "凤冈县"), Map.entry("520328", "湄潭县"), Map.entry("520329", "余庆县"),
                Map.entry("520330", "习水县"), Map.entry("520381", "赤水市"), Map.entry("520382", "仁怀市"));
        Map<String, String> actual = new HashMap<>();
        nodes().get("520300").children().forEach(node -> actual.put(node.code(), node.name()));
        assertEquals(expected, actual);
    }
    @Test void standardNamesAreAuthoritativelyFilledAndCorrectNamesAreAccepted() {
        var normalized = regions.normalize(input("520000", "520300", "520325"));
        assertEquals("贵州省", normalized.provinceName()); assertEquals("遵义市", normalized.cityName());
        assertEquals("道真仡佬族苗族自治县", normalized.districtName());
        assertEquals(normalized, regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "520000", "520300", "520325",
                "贵州省", "遵义市", "道真仡佬族苗族自治县", false, false)));
    }
    @Test void rejectsWrongNameProvinceCityAndDistrictAncestry() {
        assertEquals(400, assertThrows(ApiException.class, () -> regions.normalize(input("510000", "520300", "520325"))).status());
        assertThrows(ApiException.class, () -> regions.normalize(input("520000", "520100", "520325")));
        assertThrows(ApiException.class, () -> regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "520000", "520300", "520325",
                "四川省", null, null, false, false)));
        assertThrows(ApiException.class, () -> regions.normalize(input("52", "5203", "520325")));
    }
    @Test void allFourMunicipalitiesSkipArtificialCityLevel() {
        for (String[] pair : List.of(new String[]{"110000", "110101"}, new String[]{"120000", "120101"},
                new String[]{"310000", "310101"}, new String[]{"500000", "500101"})) {
            var snapshot = regions.normalize(input(pair[0], null, pair[1]));
            assertNull(snapshot.cityCode()); assertNull(snapshot.cityName()); assertFalse(snapshot.manualCity());
        }
        assertFalse(nodes().containsKey("110100"));
    }
    @Test void directlyAdministeredCountiesNeverAcquireInventedCityCodes() {
        for (String[] pair : List.of(new String[]{"410000", "419001"}, new String[]{"420000", "429004"},
                new String[]{"460000", "469001"}, new String[]{"650000", "659001"})) {
            var snapshot = regions.normalize(input(pair[0], null, pair[1]));
            assertNull(snapshot.cityCode()); assertNull(snapshot.cityName()); assertNotNull(snapshot.districtName());
        }
        assertFalse(nodes().containsKey("419000"));
    }
    @Test void leafCitiesMayLackCountyLayerWithoutFabrication() {
        for (String[] pair : List.of(new String[]{"440000", "441900"}, new String[]{"440000", "442000"},
                new String[]{"460000", "460400"}, new String[]{"620000", "620200"})) {
            var snapshot = regions.normalize(input(pair[0], pair[1], null));
            assertNull(snapshot.districtCode()); assertNull(snapshot.districtName()); assertFalse(snapshot.manualDistrict());
        }
    }
    @Test void hongKongMacaoTaiwanAreCoveredButReferenceCodingIsExplicit() {
        for (String code : List.of("710000", "810000", "820000")) {
            assertEquals("UPSTREAM_REFERENCE", nodes().get(code).codeSystem());
            assertFalse(nodes().get(code).children().isEmpty());
        }
        assertTrue(regions.tree().coverage().contains("不保证现行最新"));
    }
    @Test void manualCityAndDistrictAreExplicitNamesWithoutCodes() {
        var snapshot = regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "520000", null, null,
                null, " 新设城市 ", "新设区县", true, true));
        assertTrue(snapshot.manualCity()); assertTrue(snapshot.manualDistrict()); assertNull(snapshot.cityCode()); assertNull(snapshot.districtCode());
        assertEquals("新设城市", snapshot.cityName());
    }
    @Test void manualDistrictMaySupplementKnownCityAndDoesNotPretendToBeStandard() {
        var snapshot = regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "520000", "520300", null,
                null, null, "新设区县", false, true));
        assertFalse(snapshot.manualCity()); assertTrue(snapshot.manualDistrict()); assertEquals("遵义市", snapshot.cityName()); assertNull(snapshot.districtCode());
    }
    @Test void rejectsManualCodesMixedAncestryInvisibleAndExcessiveNames() {
        assertThrows(ApiException.class, () -> regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "520000", "520300", null, null, "手填", "手填", true, true)));
        assertThrows(ApiException.class, () -> regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "520000", null, "520325", null, "手填", null, true, false)));
        for (String invalid : List.of("", " ", "名\n称", "名\u202e称", "名".repeat(81))) {
            assertThrows(ApiException.class, () -> regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "520000", "520300", null, null, null, invalid, false, true)));
        }
    }
    @Test void incompleteKnownHierarchyAndUnflaggedManualNamesAreRejected() {
        assertThrows(ApiException.class, () -> regions.normalize(input("520000", null, "520325")));
        assertThrows(ApiException.class, () -> regions.normalize(input("520000", "520300", null)));
        assertThrows(ApiException.class, () -> regions.normalize(new RegionCatalog.RegionInput(regions.tree().dataVersion(), "110000", null, "110101", null, "北京市", null, false, false)));
        assertThrows(ApiException.class, () -> regions.normalize(null));
    }
    @Test void oldVersionCannotRewriteAddressAndExistingHistoricalSnapshotIsUnchanged() {
        var historical = new RegionCatalog.RegionSnapshot("historic-v1", "520000", "520300", "520321", "贵州省旧快照", "遵义市", "遵义县", false, false);
        var failure = assertThrows(ApiException.class, () -> regions.normalize(new RegionCatalog.RegionInput(historical.dataVersion(), historical.provinceCode(), historical.cityCode(), historical.districtCode(),
                historical.provinceName(), historical.cityName(), historical.districtName(), false, false)));
        assertEquals(409, failure.status()); assertEquals("REGION_DATA_VERSION_CHANGED", failure.code());
        assertEquals("遵义县", historical.districtName()); assertEquals("贵州省旧快照", historical.provinceName());
    }
    @Test void missingOrCorruptOfflineResourceFailsClosed() throws Exception {
        byte[] altered = resource("china-regions.json"); altered[20] ^= 1;
        assertThrows(IllegalStateException.class, () -> new RegionCatalog(altered));
        assertThrows(IllegalStateException.class, () -> new RegionCatalog(new byte[0]));
    }
}
