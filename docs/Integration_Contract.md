# Java与Python联调约定

新评估由 Vue 调用 Java 的研究任务接口。Java 从已授权的冻结快照取输入 调用 Python 表格宿主并保存双原因 CIF 和解释。研究展示使用训练权重及人工样例。旧规则契约供历史回读与回归。其行为记录如下。[表格契约](Research_Table_Agent_Contract.md) · [启动与接口](../backend/README.md#本地研究任务联调)

## 研究员时点图谱

在「模型验证与更新 → 冻结快照与评估」选择受试者 使用冻结快照行上的「时点图谱」。Java 在读取前后复核角色、档案和快照权限 通过同一 Bearer 宿主调用 `POST /api/research-graph/v1/timepoint`。请求仅发送运行号、受试者与快照编号、请求/输入/上下文摘要。Python 读取宿主已有的对应快照和独立上下文 返回声明的节点来源、可用性、候选路由及核验缺项。现有受控快照的回执为 `EVIDENCE_ONLY` 预测和图解释为空。七变量快照在图谱中显示未登记的模态。

两个固定人工样例请求仅含 `example`。`before-index` 调用原先验图数值参照和人工参数 返回实际有效边、双原因 CIF 和同次删边诊断。它与底层原生图之前的人工验收使用相同数值机制。`unknown-availability` 因缺失模式未获许可而阻断 预测与解释为空。快照回读为只读 每次绑定原冻结资料及独立上下文 停用授权或撤下快照后不再返回。人工样例可重复执行 无业务任务和数据库写入。需使用同时包含时点图谱接口的 Java 与 Python 版本。

| Python情况 | HTTP | Java应做什么 |
| --- | --- | --- |
| 完整输入成功 | 200 status=COMPLETED | 保存任务和结果、四阶段轨迹、版本、SYNTHETIC_DEMO标记 |
| 数据质量阻断 | 200 status=BLOCKED、qualityStatus=BLOCKED、riskScore=null | 任务BLOCKED 显示原因 不显示可用分数 |
| 格式/字段错误 | 400、VALIDATION_400 | 显示可读错误、失败审计 修正输入后创建新请求 |
| 契约/模型不匹配 | 409、AGENT_CONTRACT_MISMATCH | FAILED并保留失败原因 不使用Mock结果静默成功 |
| 同runId不同请求 | 409、RUN_ID_CONFLICT | 检查Java幂等和runId生成；禁止覆盖原结果 |
| 缓存内没有runId | 404、RUN_NOT_FOUND | 查询Java已持久化结果；若需重算 保留版本与任务关系 |
| 请求超过128KiB | 413、PAYLOAD_TOO_LARGE | 不无限重试；按100访视/500特征限制检查输入 |
| Content-Type错误 | 415、UNSUPPORTED_MEDIA_TYPE | 使用UTF-8 application/json |
| 缓存1000条已满 | 503、RUN_CAPACITY_REACHED | 展示服务不可用 保留历史结果；本机演示可重启Python |
| 网络超时/连接失败 | 无有效HTTP响应 | FAILED 记录超时或服务不可用；不能伪造阶段成功 |

所有请求日期使用YYYY-MM-DD 未来日期不合法。同日相同特征值冲突会阻断；索引访视之后的特征被排除并产生WARN。缺失模态允许WARN；没有任何可用核心认知输入时BLOCKED。

predictionWindowMonths在请求层接受6–60整数 当前演示规则实际仅支持24个月；其他有效窗口返回HTTP200/BLOCKED且无分数。前端默认24个月 并如实展示不支持的原因 不按窗口倍数插值伪造结果。BLOCKED图为空nodes/edges/paths 可以没有graphVersion；完成图必须有graphVersion。

相同runId和相同语义JSON摘要重放返回原缓存内容 包括第一次运行的durationMs；JSON字段顺序不影响摘要。返回结果经副本保护 并发同请求只生成一次缓存记录。服务端没有提供SSE、WebSocket或取消接口。

合法认知/MRI的number字段在runId身份比较时按精确数值处理：25与25.0、0与-0.0可以重放；不做数值舍入或容差合并。APOE计数/窗口仍执行原严格整数规则；真实值、日期、数据版本、数组顺序及缺字段/null差异仍冲突。Python保留首个请求、原内容摘要和实际执行耗时 不将此内存身份规则当Java持久业务幂等。

graph包含nodes与edges 节点可为ACTIVE/MISSING 边和贡献标记研究演示范围。stages只包含实际执行阶段；BLOCKED可以只执行DATA_FUSION。阶段耗时是实际计算时间 界面不应按固定百分比替代。

python_service/deepagent_contract.py负责输入校验和四阶段编排 demo_scoring.py负责演示排序。调整规则、请求字段或返回结构时 同步示例与契约测试。

### 图谱与评分的实际关系

四阶段使用同一份输入。融合选择索引日之前每项特征最新的非空观测 同日相同值归并；图中的ACTIVE节点及对应ACTIVE输入边 同决定可传给评分器的特征。缺失的评分入口视为内部执行失败 不生成替代分数。日期必须为YYYY-MM-DD 不能使用紧凑日期或ISO周日期进行字符串比较。

图箭头表示研究先验和输入资格 不表示评分器计算了APOE→认知→结局的生物中介机制。节点ACTIVE表示观测可用 不能据此认定该观测必然贡献分数：两侧海马均可用时 现有规则优先左侧；左侧缺失时才用右侧。因此右侧可显示为上下文节点 但不应被解释成已计算的额外MRI贡献。

### 业务日期边界

验证请求及三表CSV中的“不能晚于今天”统一使用现代上海业务日（UTC+08:00） 与后端`ClockConfig`的当前`Asia/Shanghai`日期一致 不随Python宿主机时区变化。Python使用标准库固定偏移 无需Windows额外安装IANA时区数据；该时钟只确定当前校验边界 不把历史观测日期转换成时间戳或推定其时区/可获得日。

每次请求校验、每次CSV行校验在开始时固定一个业务日 避免逐字段遇到午夜后产生混合边界。例如`2026-10-23T16:30:00Z`已是上海10月24日 日期`2026-10-24`合法、`2026-10-25`仍拒绝。此处有意修正旧宿主日期的接受范围：UTC机器在16:00Z后不再误拒上海当天 日期已领先上海的宿主也不能放行上海明天。原严格日期格式、真实日历、错误码、版本/字段、公式、窗口及BLOCKED保持。协议错误/审计时间戳继续使用UTC。

`python-demo-logistic-v1`是保留的旧接口标识；实际算法是加性演示规则加上下界截断 不是拟合的逻辑回归。贡献使用四位小数 基准为0.18 最终分数截断至[0.05,0.95]；解释贡献总和应结合基准、截断和舍入理解。`deepagent-causal-warning-v1`也不表示因果效应已识别。

联调时从同一提交取得服务源码、契约和示例 避免混用不同版本。

Java 业务接口见 [OpenAPI](../contracts/java-business.target.openapi.json)，共 **190 个操作**，含责任医生交接、患者说明模板与发布、七变量测试快照、研究项目与授权、批次验证预览/登记、冻结队列、双模型比较、验证病例流转、医生工作台/care gap、患者主索引、通知、审计 payload、数据更正、到期授权与批量随访。V42 以 `validation_case_prediction` 保存同一档案、不同 artifact 的预测，使比较接口读取同一冻结病例集。患者结果由 Java 过滤，研究任务复核和患者说明发布分别记录。成功 Envelope 和 Python AgentResult 格式不同。

患者首页读取本人备忘计数，详情按备忘 ID 读取本人原文。到期卡片按新卡、复习中、已延长间隔的顺序，再按到期时间和卡片 ID 返回前 20 条。

FR-25 人工监测通过 `GET /api/research/monitoring` 返回预登记批次与本人历史，`POST /api/research/monitoring/runs` 接收参考和待评批次 ID，`GET /api/research/monitoring/runs/{id}` 回读本人回执。同一研究员和批次对复用该人工样例版本下的已有回执。单个演练实例中重叠的首次提交共享一次计算及其成功回执或错误，计算失败后可以重新提交。V55 记录选择、状态与聚合输出。功能仅在显式启用的隔离演练库开放。

证据目录的 `experimentConfigs` 列出表格和图配置的发布状态以及可用包的 SHA-256。授权研究员或管理员可从 `GET /api/research/evidence/experiment-configs/{kind}` 下载（`table` 或 `graph`）。响应带固定附件名、`X-Content-SHA256` 和 `Cache-Control: no-store`。未登录、角色受限及包完整性失败分别返回 401、403 和 503。Java 记录成功下载审计，配置包不改变研究执行许可。

`GET /api/research/table-assessment-tasks/reports/{id}/validation-index` 沿用报告权限，返回 `INDEXED`、`PENDING`、`REVIEW_REQUIRED` 或 `NOT_APPLICABLE`。Java 启动和定时扫描阶段分批补齐缺失索引，按保存的报告与冻结快照核对请求、模型及输入绑定，沿用报告完成时间。绑定不符或已有索引冲突时保留原记录供核对。索引写入、修复和读侧校验均无需调用模型宿主。研究队列、项目范围、冻结队列和新验证报告只使用与完成报告及冻结快照一致的唯一索引，再在合格记录中选最新预测。冲突、重复或缺少可验证报告的索引不参与筛选、分页计数或统计。新报告保存前按相同规则重核病例快照，内容变化时返回任务状态冲突。已有完成报告与冲突记录保留供追溯；当前报告查询仍按当前合格样本匹配，历史报告内容不自动更新。

动态研究宿主支持带 Bearer 身份的 `GET /api/research-table/v1/models` 返回启动时核验通过且已加载的模型规格、类型、清单和模型文件摘要。该路由不启动推理 不读取档案和快照。Java 管理员调用 `/api/system/research-models` 将宿主回应与仓库记录对应。早期宿主没有此路由时回报 `UNSUPPORTED`。

报告导出支持HTML/PDF/JSON是研究要求 当前保留JSON资源并新增download附件入口 媒体类型与下载参数已记录于同份OpenAPI。后续变更媒体类型、下载头、错误DTO或状态时继续同步契约、调用方和测试。

## Java 业务调用

现有页面按快照提交研究任务。旧同步和异步规则 POST 拒绝新任务 可按原幂等键读取已有任务。历史任务和报告继续按原版本读取。

发送后超时不得盲目重复 POST。验证通道可按原 runId 只读核对 Python 缓存；缓存未命中不证明任务未执行。研究通道的 runId 只用于关联 原幂等键与 GET 只读取 Java 已保存任务。旧版需求中的可配置重试次数不描述当前实现。

## 获授权病例的批次验证

1. 研究员调用 `GET /api/research/validation-cohort/scopes` 读取本人全部项目和模型选项。病例明细单独分页。
2. 将选项的项目编号和模型产物 SHA-256 传给 `POST /api/research/validation-cohort/report`。同一快照可回读原报告。刷新使用相同的两个查询参数向同一路径发送 GET；读取匹配当前授权病例、冻结输入、概率、结局和观察日期的快照 查无匹配报告时返回空数据。恢复授权后可复用原报告 创建时间和历史内容不变；病例或结局更正后需要运行新的当前快照 不能把较晚创建的旧子集报告当成当前结果。读取和保存均复核最新授权。

项目已有当前冻结队列时，报告只纳入该版本中仍获授权且具有指定模型预测的入组记录，并保存队列版本。工作流按当前冻结队列和该病例的研究员查找报告。医生在流转面板看到报告摘要后，带该报告 ID 进入复核和确认结案。报告更新时需要重新进入复核。V53 升级保留旧报告和事件，已有在审病例可生成当前队列的绑定报告后重新复核。

医生工作台跳转至复核及逾期随访明细时使用 `managedOnly=true` 聚焦当前负责档案。逾期按 Asia/Shanghai 日界计算，今日安排保留在当日队列。

决策曲线按 24 月结局状态和全部阈值区间划分联合小组。任何非空小组不足五例时隐藏模型与全纳入净获益和选中人数。最低阈值以下的区间与未知结局均参与检查。
3. `COMPLETED` 表示演练指标已计算 `SUPPRESSED` 表示小组抑制 `BLOCKED` 表示等待独立验证协议。抑制和阻断时指标为空。数字出自本机 Python 子进程 Java 验证回执并持久化。该通道使用已保存的概率 模型拟合和发布另有流程。

[请求示例](../contracts/examples/validation-report.request.example.json) · [响应示例](../contracts/examples/validation-report.response.example.json)

已训练表格模型的手动快照、模型CSV、完整冻结请求及执行前读取 用Java数值范围检查 详见[变量范围](../backend/README.md#已训练表格模型的输入范围)。越界登记返回400 CSV逐行标记INVALID；null仍表示缺失 不能把越界值改成null或截断后继续。既有非法冻结快照禁止再次执行 历史结果保留追溯。该业务门槛不改变 享JSON字段或教学算术模型规格。
