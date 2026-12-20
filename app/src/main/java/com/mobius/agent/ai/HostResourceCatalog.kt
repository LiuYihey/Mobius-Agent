package com.mobius.agent.ai

import org.json.JSONArray
import org.json.JSONObject

/** 宿主资源目录里的一个操作 */
internal data class HostOpSpec(
    /** 宿主接口名，如 events.update */
    val op: String,
    /** read / write */
    val kind: String,
    /** 需要的能力，如 db:write:events */
    val capability: String,
    /** 参数约定（给模型看的人话） */
    val params: String
)

/** 宿主资源目录里的一个资源 */
internal data class HostResourceSpec(
    /** 资源名，如 events */
    val resource: String,
    /** 中文名与说明 */
    val label: String,
    val operations: List<HostOpSpec>
)

/**
 * 宿主资源目录（给 agent 自造工具配方用的「接口说明书」）
 *
 * 权限边界是 capability，不是预设动作清单：
 * 宿主把资源 × 完整 CRUD 暴露成可自省的目录，agent 缺工具时用
 * [AgentToolRecipes] 把这些 op 组合成新工具，不需要改 App。
 *
 * 这里只列**能做成独立工具配方**的资源（todo / ledger / weight / day / cycle / events）；
 * prefs / storage 是插件私有数据，仍走插件自己的能力，不进入配方白名单。
 */
internal object HostResourceCatalog {

    val resources: List<HostResourceSpec> = listOf(
        HostResourceSpec(
            resource = "events",
            label = "事件提醒（到点提醒用户；kind=cycle 的经期提醒由经期记录自动推算，不能直接改删）",
            operations = listOf(
                HostOpSpec(
                    "events.list", "read", "db:read:events",
                    "可选 includeCycle（默认 true）；返回 items：id / title / kind / atMillis / repeatRule / notifyBeforeMin / note"
                ),
                HostOpSpec("events.get", "read", "db:read:events", "id"),
                HostOpSpec(
                    "events.add", "write", "db:write:events",
                    "title、atMillis（下一次触发时刻，毫秒时间戳，必填）；可选 kind（默认 custom）、" +
                        "repeatRule（none / daily / yearly / monthly）、notifyBeforeMin、note；写完自动重排提醒调度"
                ),
                HostOpSpec(
                    "events.update", "write", "db:write:events",
                    "id + 任意要改的字段：title / atMillis / repeatRule / notifyBeforeMin / note；" +
                        "kind=cycle 的经期提醒会拒绝；写完自动重排提醒调度"
                ),
                HostOpSpec(
                    "events.remove", "write", "db:write:events",
                    "id；kind=cycle 的经期提醒会拒绝；自动取消并重排提醒调度"
                )
            )
        ),
        HostResourceSpec(
            resource = "todo",
            label = "今日待办",
            operations = listOf(
                HostOpSpec(
                    "todo.listToday", "read", "db:read:todo",
                    "无参数；返回今天该看到的待办（含从之前顺延来的未完成项，以及今天完成的顺延项）；" +
                        "items：id / content / done / zone / dayKey / doneAt / carried"
                ),
                HostOpSpec(
                    "todo.listByDay", "read", "db:read:todo",
                    "dayKey（yyyyMMdd）；返回那一天原本的清单（完成状态保留，只有删除才消失）"
                ),
                HostOpSpec("todo.todaySummary", "read", "db:read:todo", "无参数；返回 text"),
                HostOpSpec("todo.add", "write", "db:write:todo", "content；可选 zone（hot / chill）；新待办记在今天"),
                HostOpSpec("todo.update", "write", "db:write:todo", "id、content"),
                HostOpSpec("todo.setDone", "write", "db:write:todo", "id、done（true / false）"),
                HostOpSpec("todo.setZone", "write", "db:write:todo", "id、zone（hot / chill；空串恢复自动分区）"),
                HostOpSpec("todo.remove", "write", "db:write:todo", "id")
            )
        ),
        HostResourceSpec(
            resource = "ledger",
            label = "记账",
            operations = listOf(
                HostOpSpec("ledger.list", "read", "db:read:ledger", "可选 from / to（毫秒时间戳，默认本月）；返回 items"),
                HostOpSpec("ledger.summary", "read", "db:read:ledger", "可选 from / to；返回 text / totalCents"),
                HostOpSpec("ledger.sumByCategory", "read", "db:read:ledger", "可选 from / to；返回 items：category / totalCents"),
                HostOpSpec(
                    "ledger.add", "write", "db:write:ledger",
                    "amount（元）或 amountCents；可选 note、category、occurredAt（毫秒时间戳）"
                ),
                HostOpSpec(
                    "ledger.update", "write", "db:write:ledger",
                    "id + 任意要改的字段：amount / amountCents / note / category / occurredAt"
                ),
                HostOpSpec("ledger.setCategory", "write", "db:write:ledger", "id、category"),
                HostOpSpec("ledger.remove", "write", "db:write:ledger", "id")
            )
        ),
        HostResourceSpec(
            resource = "weight",
            label = "体重记录",
            operations = listOf(
                HostOpSpec("weight.list", "read", "db:read:weight", "无参数；返回 items：id / kg / recordedAt / note"),
                HostOpSpec("weight.summary", "read", "db:read:weight", "无参数；返回 text / latestKg / count / changeKg"),
                HostOpSpec("weight.add", "write", "db:write:weight", "kg（>0）；可选 note、recordedAt（毫秒时间戳）"),
                HostOpSpec("weight.update", "write", "db:write:weight", "id + 任意要改的字段：kg / note / recordedAt"),
                HostOpSpec("weight.remove", "write", "db:write:weight", "id")
            )
        ),
        HostResourceSpec(
            resource = "day",
            label = "重要日子（倒数日 / 正数日；没有 update，要改就 remove 后 add）",
            operations = listOf(
                HostOpSpec("day.list", "read", "db:read:important_days", "无参数；返回 items"),
                HostOpSpec("day.summary", "read", "db:read:important_days", "无参数；返回 text"),
                HostOpSpec(
                    "day.add", "write", "db:write:important_days",
                    "title、month（1-12）、day（1-31）；可选 year、type、direction（countdown / countup）、" +
                        "note、remindBeforeDays、remindYearly"
                ),
                HostOpSpec("day.remove", "write", "db:write:important_days", "id；会连带取消它对应的提醒")
            )
        ),
        HostResourceSpec(
            resource = "cycle",
            label = "经期记录与预测（没有 update，要改就 remove 后 add）",
            operations = listOf(
                HostOpSpec("cycle.status", "read", "db:read:cycles", "无参数；返回 records / averageLength / nextStart / reminders"),
                HostOpSpec("cycle.prediction", "read", "db:read:cycles", "无参数；返回 nextStart / averageLength / text"),
                HostOpSpec(
                    "cycle.add", "write", "db:write:cycles",
                    "startDate（yyyy-MM-dd）；可选 periodDays、cycleLength"
                ),
                HostOpSpec("cycle.remove", "write", "db:write:cycles", "id")
            )
        )
    )

    /** 允许做成工具配方的 op → 所需能力 */
    val allowedOps: Map<String, String> = resources
        .flatMap { it.operations }
        .associate { it.op to it.capability }

    /** 只读 op（重复调用不产生新信息） */
    val readOps: Set<String> = resources
        .flatMap { it.operations }
        .filter { it.kind == "read" }
        .map { it.op }
        .toSet()

    fun isAllowedOp(op: String): Boolean = op in allowedOps

    fun opCapability(op: String): String? = allowedOps[op]

    fun isReadOp(op: String): Boolean = op in readOps

    /**
     * 给模型看的目录（JSON）
     *
     * 一次拿全：每个资源有哪些 op、参数、需要什么能力、自动副作用是什么。
     * 不需要改 App —— 用 [AgentToolRecipes] 的 tool.recipe.create 组合成新工具即可。
     */
    fun describe(): String {
        val resourceArray = JSONArray()
        resources.forEach { resource ->
            val opArray = JSONArray()
            resource.operations.forEach { op ->
                opArray.put(
                    JSONObject()
                        .put("op", op.op)
                        .put("kind", op.kind)
                        .put("capability", op.capability)
                        .put("params", op.params)
                )
            }
            resourceArray.put(
                JSONObject()
                    .put("resource", resource.resource)
                    .put("label", resource.label)
                    .put("operations", opArray)
            )
        }
        return JSONObject()
            .put(
                "usage",
                "工具配方格式：recipe={\"steps\":[{\"op\":\"events.update\",\"args\":{\"id\":\"\$id\",\"title\":\"\$title\"}}]}。" +
                    "args 里以 $ 开头的字符串引用工具调用参数（调用时没传就跳过该字段），其它值是字面量；" +
                    "steps 可以有多步，按顺序执行，每步的宿主接口都会校验参数和能力。" +
                    "用 tool.recipe.create 创建，建好立刻出现在你的工具表里，下一轮就能调用，不需要改 App。" +
                    "工具名带点命名空间（如 reminder.edit），上线时点会变成下划线，不能和已有工具撞名。" +
                    "prefs / storage 是插件私有数据，不能做成独立工具配方；要带界面或复杂逻辑仍走插件工厂。"
            )
            .put("resources", resourceArray)
            .toString()
    }
}
