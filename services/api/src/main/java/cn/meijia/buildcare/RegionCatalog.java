package cn.meijia.buildcare;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 随应用发布的只读版本化目录；不会在请求或启动时访问外部区划源。 */
@Component
public final class RegionCatalog {
    static final String DATA_SHA256 = "043e5167f15cecb484819ecb34b9e01cefcccf5186c3f8f44f337b1ea8d56278";
    public record RegionNode(String code, String name, String level, String codeSystem, List<RegionNode> children) {
        public RegionNode { children = children == null ? List.of() : List.copyOf(children); }
    }
    public record Catalog(String dataVersion, String sourceDate, String coverage, List<RegionNode> provinces) {
        public Catalog { provinces = provinces == null ? List.of() : List.copyOf(provinces); }
    }
    public record RegionInput(String dataVersion, String provinceCode, String cityCode, String districtCode,
            String provinceName, String cityName, String districtName, boolean manualCity, boolean manualDistrict) {}
    /** 项目应原样保存该快照，目录升级时不得回填、覆盖历史名称。 */
    public record RegionSnapshot(String dataVersion, String provinceCode, String cityCode, String districtCode,
            String provinceName, String cityName, String districtName, boolean manualCity, boolean manualDistrict) {}

    private final Catalog catalog;
    private final Map<String, RegionNode> nodes;
    private final Map<String, String> parents;

    public RegionCatalog() { this(readResource()); }

    RegionCatalog(byte[] bytes) {
        try {
            if (!DATA_SHA256.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))))
                throw new IllegalStateException("离线地区目录校验失败，拒绝使用未知数据");
            catalog = new Gson().fromJson(new String(bytes, StandardCharsets.UTF_8), Catalog.class);
            if (catalog == null || catalog.dataVersion() == null || catalog.sourceDate() == null
                    || catalog.coverage() == null || catalog.provinces().size() != 34)
                throw new IllegalStateException("离线地区目录元数据缺失");
            Map<String, RegionNode> index = new HashMap<>();
            Map<String, String> parentIndex = new HashMap<>();
            for (RegionNode province : catalog.provinces()) index(province, null, index, parentIndex);
            nodes = Map.copyOf(index);
            parents = Map.copyOf(parentIndex);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("地区目录校验不可用", failure);
        }
    }

    public Catalog tree() { return catalog; }

    /** 只校验新建/明确修改的地址；旧项目不改地址时应保留原快照。 */
    public RegionSnapshot normalize(RegionInput input) {
        if (input == null) throw invalid("请选择项目地区");
        if (!catalog.dataVersion().equals(input.dataVersion()))
            throw new ApiException(409, "REGION_DATA_VERSION_CHANGED", "地区目录已更新，请重新载入并选择；历史项目地址保持原快照");
        RegionNode province = requireNode(input.provinceCode(), "PROVINCE", null);
        String provinceName = standardName(input.provinceName(), province);
        String cityCode = optional(input.cityCode()), districtCode = optional(input.districtCode());
        String cityName = null, districtName = null;
        RegionNode parent = province;
        if (input.manualCity()) {
            if (cityCode != null || districtCode != null || !input.manualDistrict())
                throw invalid("手填城市不得提供标准编码，其区县也须明确手填");
            cityName = manualName(input.cityName());
        } else if (cityCode != null) {
            parent = requireNode(cityCode, "CITY", province.code());
            cityName = standardName(input.cityName(), parent);
        } else {
            if (optional(input.cityName()) != null) throw invalid("缺少市级层时不得伪填城市名称");
            if (province.children().stream().noneMatch(node -> "DISTRICT".equals(node.level())))
                throw invalid("请选择城市或明确使用手填城市");
        }
        if (input.manualDistrict()) {
            if (districtCode != null) throw invalid("手填区县不得提供标准编码");
            districtName = manualName(input.districtName());
        } else if (districtCode != null) {
            RegionNode district = requireNode(districtCode, "DISTRICT", parent.code());
            districtName = standardName(input.districtName(), district);
        } else {
            if (!parent.children().isEmpty()) throw invalid("请选择区县或明确使用手填区县");
            if (optional(input.districtName()) != null) throw invalid("缺少区县层时不得伪填区县名称");
        }
        return new RegionSnapshot(catalog.dataVersion(), province.code(), cityCode, districtCode,
                provinceName, cityName, districtName, input.manualCity(), input.manualDistrict());
    }

    private RegionNode requireNode(String code, String level, String parent) {
        String value = optional(code);
        RegionNode node = value == null ? null : nodes.get(value);
        if (node == null || !level.equals(node.level()) || !java.util.Objects.equals(parent, parents.get(value)))
            throw invalid("地区编码或所属层级无效，请重新选择");
        return node;
    }

    private static String standardName(String submitted, RegionNode node) {
        String name = optional(submitted);
        if (name != null && !name.equals(node.name())) throw invalid("地区名称与标准编码不一致");
        return node.name();
    }

    private static String manualName(String value) {
        String name = optional(value);
        if (name == null || name.codePointCount(0, name.length()) > 80
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            throw invalid("手填地区名称须为1至80个可见字符");
        return name;
    }

    private static String optional(String value) { return value == null || value.isBlank() ? null : value.strip(); }
    private static ApiException invalid(String message) { return new ApiException(400, "REGION_INVALID", message); }

    private static void index(RegionNode node, RegionNode parent, Map<String, RegionNode> nodes, Map<String, String> parents) {
        if (node == null || node.code() == null || !node.code().matches("[0-9]{6}")
                || node.name() == null || node.name().isBlank() || nodes.putIfAbsent(node.code(), node) != null
                || !List.of("MCA_BASED", "UPSTREAM_REFERENCE").contains(node.codeSystem()))
            throw new IllegalStateException("离线地区目录节点无效或重复");
        boolean valid = parent == null ? "PROVINCE".equals(node.level())
                : "PROVINCE".equals(parent.level()) ? List.of("CITY", "DISTRICT").contains(node.level())
                : "CITY".equals(parent.level()) && "DISTRICT".equals(node.level());
        if (!valid || ("DISTRICT".equals(node.level()) && !node.children().isEmpty()))
            throw new IllegalStateException("离线地区目录层级无效");
        if (parent != null) parents.put(node.code(), parent.code());
        for (RegionNode child : node.children()) index(child, node, nodes, parents);
    }

    private static byte[] readResource() {
        try (InputStream stream = RegionCatalog.class.getResourceAsStream("/regions/china-regions.json")) {
            if (stream == null) throw new IllegalStateException("离线地区目录未随应用发布");
            return stream.readAllBytes();
        } catch (IOException failure) {
            throw new IllegalStateException("离线地区目录读取失败", failure);
        }
    }
}
