# 改插件（plugin-update）

改一个**已经装在工作区里**的插件，只有这一条路，按顺序走完。

## 顺序

1. `plugin.list` —— 先看有哪些插件：id、名称、版本、声明的工具。
2. `plugin.skill` —— 可视化范式与配色；`plugin.update.skill` —— 就是这份说明书。没读说明书，`plugin.update` 不会把代码给你。
3. `plugin.update(id)` —— 打开更新会话：把这个插件的**完整代码**（manifest + 页面）读进草稿。
4. `plugin.draft.read(id, part)` —— 读清楚现在的结构。manifest 一次读完；页面长就按 offset / length 分段读完，别只看开头。
5. `plugin.draft.edit(id, part, find, replace)` / `plugin.draft.write(id, part, content, append)` —— 改完落盘，改一处落一处。
6. `plugin.draft.test(id)` —— 跑测试：manifest 校验、页面协议、离屏渲染、工具试跑、接口声明核对。没过就回第 5 步改到过。
7. `plugin.draft.publish(id)` —— 测试通过后推送进工作区，版本号自动进一位。
8. `report_to_user` —— 推送完再汇报，任务结束。

## 规矩

- **只有 `plugin.update` 能把已装插件的完整代码读进草稿**。没开更新会话之前，对已装插件的草稿读取、写入、测试、推送都会被拒绝。
- **测试没通过不能汇报**：草稿没测过、测过之后又改过、上次没过，`report_to_user` 都会被拒绝；测试通过但还没推送，也会先让你推送。
- 结构没读清楚就不要动手：先用 `plugin.draft.read` 看完 manifest 和页面，再决定改哪几处。
- 改到一半不想改了：`plugin.draft.discard(id)` 把草稿扔掉，再汇报。
- 页面保持单文件、不引外部资源，`__dfOnChange` / `__dfHandleTool` 都要在。
- 页面新调的宿主接口要在 manifest 的 `queries` 里声明、在 `capabilities` 里申请能力，测试会逐个核对。
