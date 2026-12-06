package com.mobius.agent.travel

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 一个带坐标的地点
 */
data class GeoPoint(
    val name: String,
    val lat: Double,
    val lon: Double
)

/**
 * 地名词典 + 距离 + 档位
 *
 * 全部本地算，不调任何地图 API：
 * - 用户的所在城市在引导里填过（`user_profile.city`）
 * - 随机目的地从国内外景点池里本地抽取，不调用模型
 * - 用户手输的地点也尽量认
 *
 * 已知坐标用距离算档；未知的趣味地点由 agent 给一次建议，
 * 解析失败时回落到中档，不再把所有未知地点机械地塞成同一个 60 分钟。
 */
object GeoTable {

    /** 本地完全无法判断时的中档兜底（分钟） */
    const val FALLBACK_MINUTES = 40

    /** 赛博旅行的五档专注时长 */
    val TIERS = listOf(20, 30, 40, 50, 60)

    /**
     * 距离 → 建议时长
     *
     * 分档刻意粗：用户要的是「大概坐多久」，不是精确旅行时间。
     * 2000 km 上下都在 40 分钟 —— 京都（约 1900 km）落在这一档。
     */
    fun suggestMinutes(distanceKm: Double?): Int = when {
        distanceKm == null -> FALLBACK_MINUTES
        distanceKm <= 400 -> 20
        distanceKm <= 1300 -> 30
        distanceKm <= 2600 -> 40
        distanceKm <= 6500 -> 50
        else -> 60
    }

    /**
     * 随机目的地池：国内景点占多数，兼顾少量国外远景。
     * 所有条目都在坐标表中，因此不会因为随机到国外而统一落到 60 分钟。
     */
    fun randomDestination(
        city: String?,
        visited: Collection<String>,
        random: kotlin.random.Random = kotlin.random.Random
    ): GeoPoint {
        val visitedCanonical = visited.mapNotNull { find(it)?.name }
        val from = find(city)
        val candidates = RANDOM_POOL.filter { point ->
            from == null || distanceKm(from, point) > 25.0
        }.ifEmpty { RANDOM_POOL }
        val weights = candidates.map { point ->
            // 去过不是永久排除：重复去过的权重继续降低，但永远保留被选中的机会。
            when (visitedCanonical.count { it == point.name }) {
                0 -> 1.0
                1 -> 0.28
                else -> 0.08
            }
        }
        val total = weights.sum()
        var ticket = random.nextDouble(total)
        for (index in candidates.indices) {
            ticket -= weights[index]
            if (ticket <= 0.0) return candidates[index]
        }
        return candidates.last()
    }

    /** 把 agent 给出的时长收敛到五档；非法值返回 null，不偷偷变成 60。 */
    fun normalizeTier(raw: Int?): Int? {
        if (raw == null || raw <= 0) return null
        return TIERS.minByOrNull { kotlin.math.abs(it - raw) }
    }

    /** 城市 + 目的地 → 建议分钟数 */
    fun suggestMinutes(city: String?, destination: String?): Int {
        val from = find(city) ?: return FALLBACK_MINUTES
        val to = find(destination) ?: return FALLBACK_MINUTES
        return suggestMinutes(distanceKm(from, to))
    }

    /** 两个坐标之间的球面距离（公里） */
    fun distanceKm(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_KM * asin(min(1.0, sqrt(h)))
    }

    /**
     * 查坐标
     *
     * 先精确匹配，再去掉「市 / 省 / 自治区」这类后缀，
     * 最后做一次双向包含（「京都」↔「京都府」，「挪威的峡湾」↔「峡湾」）。
     */
    fun find(raw: String?): GeoPoint? {
        val name = raw?.trim().orEmpty()
        if (name.isEmpty()) return null
        val normalized = normalize(name)

        ALL.firstOrNull { it.name == name }?.let { return it }
        ALL.firstOrNull { normalize(it.name) == normalized }?.let { return it }
        ALIASES[normalized]?.let { alias -> ALL.firstOrNull { normalize(it.name) == alias } }?.let { return it }
        return ALL.firstOrNull {
            val candidate = normalize(it.name)
            candidate.contains(normalized) || normalized.contains(candidate)
        }
    }

    private val ALIASES = mapOf(
        "hangzhou" to "杭州",
        "beijing" to "北京",
        "shanghai" to "上海",
        "shenzhen" to "深圳",
        "guangzhou" to "广州",
        "nanjing" to "南京",
        "suzhou" to "苏州",
        "chengdu" to "成都",
        "chongqing" to "重庆",
        "wuhan" to "武汉",
        "xian" to "西安",
        "xi'an" to "西安",
        "kyoto" to "京都",
        "tokyo" to "东京",
        "bali" to "巴厘岛",
        "chiangmai" to "泰国清迈",
        "iceland" to "冰岛"
    )

    private fun normalize(value: String): String = value
        .lowercase()
        .replace(" ", "")
        .removeSuffix("市")
        .removeSuffix("省")
        .removeSuffix("自治区")
        .removeSuffix("地区")
        .removeSuffix("府")
        .removeSuffix("县")

    private const val EARTH_RADIUS_KM = 6371.0

    private val CITIES = listOf(
        GeoPoint("北京", 39.90, 116.41),
        GeoPoint("上海", 31.23, 121.47),
        GeoPoint("广州", 23.13, 113.26),
        GeoPoint("深圳", 22.54, 114.06),
        GeoPoint("杭州", 30.27, 120.16),
        GeoPoint("南京", 32.06, 118.80),
        GeoPoint("苏州", 31.30, 120.58),
        GeoPoint("成都", 30.57, 104.07),
        GeoPoint("重庆", 29.56, 106.55),
        GeoPoint("武汉", 30.59, 114.31),
        GeoPoint("西安", 34.34, 108.94),
        GeoPoint("天津", 39.13, 117.20),
        GeoPoint("长沙", 28.23, 112.94),
        GeoPoint("郑州", 34.75, 113.63),
        GeoPoint("青岛", 36.07, 120.38),
        GeoPoint("济南", 36.65, 117.12),
        GeoPoint("合肥", 31.82, 117.23),
        GeoPoint("福州", 26.08, 119.30),
        GeoPoint("厦门", 24.48, 118.09),
        GeoPoint("南昌", 28.68, 115.86),
        GeoPoint("宁波", 29.87, 121.54),
        GeoPoint("无锡", 31.49, 120.31),
        GeoPoint("大连", 38.91, 121.61),
        GeoPoint("沈阳", 41.80, 123.43),
        GeoPoint("哈尔滨", 45.80, 126.53),
        GeoPoint("长春", 43.82, 125.32),
        GeoPoint("石家庄", 38.04, 114.51),
        GeoPoint("太原", 37.87, 112.55),
        GeoPoint("呼和浩特", 40.84, 111.75),
        GeoPoint("兰州", 36.06, 103.83),
        GeoPoint("西宁", 36.62, 101.78),
        GeoPoint("银川", 38.49, 106.23),
        GeoPoint("乌鲁木齐", 43.83, 87.62),
        GeoPoint("拉萨", 29.65, 91.14),
        GeoPoint("昆明", 25.04, 102.72),
        GeoPoint("贵阳", 26.65, 106.63),
        GeoPoint("南宁", 22.82, 108.32),
        GeoPoint("海口", 20.04, 110.32),
        GeoPoint("三亚", 18.25, 109.51),
        GeoPoint("珠海", 22.27, 113.58),
        GeoPoint("佛山", 23.02, 113.12),
        GeoPoint("东莞", 23.02, 113.75),
        GeoPoint("中山", 22.52, 113.39),
        GeoPoint("惠州", 23.11, 114.42),
        GeoPoint("温州", 27.99, 120.70),
        GeoPoint("绍兴", 30.00, 120.58),
        GeoPoint("嘉兴", 30.75, 120.76),
        GeoPoint("金华", 29.08, 119.65),
        GeoPoint("台州", 28.66, 121.42),
        GeoPoint("常州", 31.81, 119.97),
        GeoPoint("南通", 31.98, 120.89),
        GeoPoint("徐州", 34.26, 117.18),
        GeoPoint("扬州", 32.39, 119.42),
        GeoPoint("烟台", 37.46, 121.45),
        GeoPoint("潍坊", 36.71, 119.16),
        GeoPoint("洛阳", 34.62, 112.45),
        GeoPoint("保定", 38.87, 115.46),
        GeoPoint("唐山", 39.63, 118.18),
        GeoPoint("桂林", 25.27, 110.29),
        GeoPoint("丽江", 26.86, 100.23),
        GeoPoint("大理", 25.61, 100.27),
        GeoPoint("香格里拉", 27.83, 99.70),
        GeoPoint("九寨沟", 33.26, 103.92),
        GeoPoint("张家界", 29.12, 110.48),
        GeoPoint("凤凰古城", 27.95, 109.60),
        GeoPoint("厦门鼓浪屿", 24.45, 118.07),
        GeoPoint("泉州", 24.87, 118.68),
        GeoPoint("福州平潭岛", 25.50, 119.79),
        GeoPoint("舟山群岛", 30.00, 122.20),
        GeoPoint("杭州西湖", 30.24, 120.15),
        GeoPoint("苏州园林", 31.32, 120.62),
        GeoPoint("南京夫子庙", 32.02, 118.79),
        GeoPoint("扬州瘦西湖", 32.41, 119.42),
        GeoPoint("黄山", 29.71, 118.34),
        GeoPoint("婺源", 29.25, 117.86),
        GeoPoint("景德镇", 29.27, 117.18),
        GeoPoint("武汉东湖", 30.55, 114.37),
        GeoPoint("长沙橘子洲", 28.19, 112.97),
        GeoPoint("重庆洪崖洞", 29.56, 106.58),
        GeoPoint("成都宽窄巷子", 30.67, 104.06),
        GeoPoint("西安大雁塔", 34.22, 108.96),
        GeoPoint("北京故宫", 39.92, 116.40),
        GeoPoint("北京长城", 40.43, 116.57),
        GeoPoint("青岛海边", 36.06, 120.38),
        GeoPoint("威海", 37.51, 122.12),
        GeoPoint("大连海滨", 38.91, 121.61),
        GeoPoint("哈尔滨冰雪大世界", 45.81, 126.54),
        GeoPoint("长白山", 42.01, 128.06),
        GeoPoint("呼伦贝尔草原", 49.21, 119.77),
        GeoPoint("敦煌莫高窟", 40.04, 94.81),
        GeoPoint("青海湖", 36.90, 100.19),
        GeoPoint("茶卡盐湖", 36.70, 99.08),
        GeoPoint("新疆喀纳斯", 48.70, 87.03),
        GeoPoint("吐鲁番", 42.95, 89.18),
        GeoPoint("拉萨布达拉宫", 29.66, 91.12),
        GeoPoint("纳木错", 30.78, 90.60),
        GeoPoint("贵阳黔灵山", 26.60, 106.71),
        GeoPoint("荔波小七孔", 25.29, 107.88),
        GeoPoint("南宁青秀山", 22.79, 108.39),
        GeoPoint("阳朔", 24.78, 110.49),
        GeoPoint("三亚亚龙湾", 18.22, 109.64),
        GeoPoint("万宁", 18.80, 110.39),
        GeoPoint("香港维多利亚港", 22.28, 114.18),
        GeoPoint("澳门历史城区", 22.20, 113.54),
        GeoPoint("台北", 25.03, 121.57),
        GeoPoint("垦丁", 21.95, 120.80)
    )

    /**
     * 随机目的地池：国内景点占多数，兼顾少量国外远景。
     * 所有条目都能直接算距离；手工输入仍可使用完整 [CITIES]。
     */
    private val INTERNATIONAL = listOf(
        GeoPoint("京都", 35.01, 135.77),
        GeoPoint("北海道", 43.06, 141.35),
        GeoPoint("巴厘岛", -8.65, 115.22),
        GeoPoint("泰国清迈", 18.79, 98.99),
        GeoPoint("越南的会安", 15.88, 108.33),
        GeoPoint("新加坡", 1.35, 103.82),
        GeoPoint("吉隆坡", 3.14, 101.69),
        GeoPoint("首尔", 37.57, 126.98),
        GeoPoint("东京", 35.68, 139.69),
        GeoPoint("冰岛", 64.15, -21.94),
        GeoPoint("挪威的峡湾", 60.39, 5.32),
        GeoPoint("芬兰的雪原", 66.50, 25.73),
        GeoPoint("苏格兰高地", 57.48, -4.22),
        GeoPoint("阿尔卑斯山", 45.92, 6.87),
        GeoPoint("格陵兰", 64.18, -51.72),
        GeoPoint("俄罗斯的贝加尔湖", 52.29, 104.28),
        GeoPoint("捷克的布拉格老城", 50.08, 14.44),
        GeoPoint("瑞士的雪峰", 46.02, 7.75),
        GeoPoint("里斯本", 38.72, -9.14),
        GeoPoint("希腊的圣托里尼", 36.39, 25.46),
        GeoPoint("摩洛哥", 31.63, -8.01),
        GeoPoint("西班牙的安达卢西亚", 37.39, -5.98),
        GeoPoint("墨西哥的 Oaxaca", 17.07, -96.73),
        GeoPoint("意大利的 Amalfi", 40.63, 14.60)
    )

    /** 国内景点单独成组，保证随机池里国内目的地占绝对多数。 */
    private val DESTINATION_SCENIC = listOf(
        GeoPoint("大理", 25.61, 100.27),
        GeoPoint("香格里拉", 27.83, 99.70),
        GeoPoint("九寨沟", 33.26, 103.92),
        GeoPoint("张家界", 29.12, 110.48),
        GeoPoint("凤凰古城", 27.95, 109.60),
        GeoPoint("厦门鼓浪屿", 24.45, 118.07),
        GeoPoint("泉州", 24.87, 118.68),
        GeoPoint("福州平潭岛", 25.50, 119.79),
        GeoPoint("舟山群岛", 30.00, 122.20),
        GeoPoint("杭州西湖", 30.24, 120.15),
        GeoPoint("苏州园林", 31.32, 120.62),
        GeoPoint("南京夫子庙", 32.02, 118.79),
        GeoPoint("扬州瘦西湖", 32.41, 119.42),
        GeoPoint("黄山", 29.71, 118.34),
        GeoPoint("婺源", 29.25, 117.86),
        GeoPoint("景德镇", 29.27, 117.18),
        GeoPoint("武汉东湖", 30.55, 114.37),
        GeoPoint("长沙橘子洲", 28.19, 112.97),
        GeoPoint("重庆洪崖洞", 29.56, 106.58),
        GeoPoint("成都宽窄巷子", 30.67, 104.06),
        GeoPoint("西安大雁塔", 34.22, 108.96),
        GeoPoint("北京故宫", 39.92, 116.40),
        GeoPoint("北京长城", 40.43, 116.57),
        GeoPoint("青岛海边", 36.06, 120.38),
        GeoPoint("威海", 37.51, 122.12),
        GeoPoint("大连海滨", 38.91, 121.61),
        GeoPoint("哈尔滨冰雪大世界", 45.81, 126.54),
        GeoPoint("长白山", 42.01, 128.06),
        GeoPoint("呼伦贝尔草原", 49.21, 119.77),
        GeoPoint("敦煌莫高窟", 40.04, 94.81),
        GeoPoint("青海湖", 36.90, 100.19),
        GeoPoint("茶卡盐湖", 36.70, 99.08),
        GeoPoint("新疆喀纳斯", 48.70, 87.03),
        GeoPoint("吐鲁番", 42.95, 89.18),
        GeoPoint("拉萨布达拉宫", 29.66, 91.12),
        GeoPoint("纳木错", 30.78, 90.60),
        GeoPoint("贵阳黔灵山", 26.60, 106.71),
        GeoPoint("荔波小七孔", 25.29, 107.88),
        GeoPoint("南宁青秀山", 22.79, 108.39),
        GeoPoint("阳朔", 24.78, 110.49),
        GeoPoint("三亚亚龙湾", 18.22, 109.64),
        GeoPoint("万宁", 18.80, 110.39),
        GeoPoint("香港维多利亚港", 22.28, 114.18),
        GeoPoint("澳门历史城区", 22.20, 113.54),
        GeoPoint("台北", 25.03, 121.57),
        GeoPoint("垦丁", 21.95, 120.80),
        GeoPoint("桂林", 25.27, 110.29),
        GeoPoint("丽江", 26.86, 100.23)
    )

    private val RANDOM_POOL = DESTINATION_SCENIC + INTERNATIONAL

    /** 城市与景点共用坐标查询；同名地点只保留一条。 */
    private val ALL = (CITIES + DESTINATION_SCENIC + INTERNATIONAL).distinctBy { it.name }

    /** 随机挑选时用于输入框滚动的展示名。 */
    fun destinationNames(): List<String> = RANDOM_POOL.map { it.name }
}
