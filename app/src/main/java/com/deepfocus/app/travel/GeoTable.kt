package com.deepfocus.app.travel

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
 * - 目的地主要是那 20 个它常去的地方，用户手输的也尽量认
 *
 * 认不出坐标时按 [FALLBACK_MINUTES] 兜底 —— 宁可给个普通时长，
 * 也不要因为「查不到杭州」就把出发按钮卡死。
 */
object GeoTable {

    /** 认不出坐标时用的默认时长（分钟） */
    const val FALLBACK_MINUTES = 60

    /** 可选档位，15 分钟一档 */
    val TIERS = listOf(30, 45, 60, 75, 90)

    /**
     * 距离 → 建议时长
     *
     * 分档刻意粗：用户要的是「大概坐多久」，不是精确旅行时间。
     * 2000 km 上下都在 45 分钟 —— 京都（约 1900 km）落在这一档。
     */
    fun suggestMinutes(distanceKm: Double?): Int = when {
        distanceKm == null -> FALLBACK_MINUTES
        distanceKm <= 1000 -> 30
        distanceKm <= 2000 -> 45
        distanceKm <= 4000 -> 60
        distanceKm <= 7000 -> 75
        else -> 90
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
        return ALL.firstOrNull {
            normalize(it.name).contains(normalized) || normalized.contains(normalize(it.name))
        }
    }

    private fun normalize(value: String): String = value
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
        GeoPoint("丽江", 26.86, 100.23)
    )

    /**
     * 目的地坐标
     *
     * 和 `TravelWorkflow` 里那两套冷暖候选名单一一对应 ——
     * 它挑的地方必须能算距离，否则每趟都退化成 60 分钟。
     */
    private val DESTINATIONS = listOf(
        // 冷的
        GeoPoint("冰岛", 64.15, -21.94),
        GeoPoint("挪威的峡湾", 60.39, 5.32),
        GeoPoint("芬兰的雪原", 66.50, 25.73),
        GeoPoint("北海道", 43.06, 141.35),
        GeoPoint("苏格兰高地", 57.48, -4.22),
        GeoPoint("阿尔卑斯山", 45.92, 6.87),
        GeoPoint("格陵兰", 64.18, -51.72),
        GeoPoint("俄罗斯的贝加尔湖", 52.29, 104.28),
        GeoPoint("捷克的布拉格老城", 50.08, 14.44),
        GeoPoint("瑞士的雪峰", 46.02, 7.75),
        // 暖的
        GeoPoint("京都", 35.01, 135.77),
        GeoPoint("巴厘岛", -8.65, 115.22),
        GeoPoint("里斯本", 38.72, -9.14),
        GeoPoint("希腊的圣托里尼", 36.39, 25.46),
        GeoPoint("越南的会安", 15.88, 108.33),
        GeoPoint("摩洛哥", 31.63, -8.01),
        GeoPoint("西班牙的安达卢西亚", 37.39, -5.98),
        GeoPoint("泰国清迈", 18.79, 98.99),
        GeoPoint("墨西哥的 Oaxaca", 17.07, -96.73),
        GeoPoint("意大利的 Amalfi", 40.63, 14.60)
    )

    private val ALL = CITIES + DESTINATIONS
}
