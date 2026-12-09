# MySQL 8 专用测试库验收

本页服务历史需求 V3.2 的数据库和历史恢复验收。仓库以 MySQL 8 为目标，默认 CI 使用 H2。下列步骤只面向专用 MySQL 8 测试实例和公开构造数据。当前集成候选已完成 **V1–V54 全新启动和 V51→V54 升级**。备份恢复与租约恢复见历史执行记录。生产部署、真实评估中途杀进程与生产备份策略仍待验收。请使用独立的测试实例。

## V52–V54 集成验收（2026-12-09）

- 在独立 MySQL 8.0.46 容器的两个新库启动同一集成构建。全新库应用 54 条迁移，V51 测试库只补 V52、V53、V54。两个 V54 库均通过 Hibernate 校验和应用健康检查。
- 核对 V52/V53 的验证流程事件报告引用、冻结队列引用以及 V54 的批次请求摘要。升级前的一条人工批次保持空摘要，可按原键回读，原预约未增加。
- 人工阻断验证索引写入时，已完成报告仍可读取。解除故障后定时任务仅补一条索引，保留原报告完成时间和输入摘要，患者访问返回 403。
- 人工阻断第二条批次回执时，首条预约与回执提交，第二条预约回滚。Java 正常重启后保留已提交回执，解除故障后原请求仅续办第二条。同键同请求回读一致，同键改请求返回 409。原两条预约各修订一次。

**V42 状态**：已在隔离 MySQL 8.0.46 完成 **V1–V42 fresh** 与 **V41→V42 升级**；`validation_case_prediction` 的主键、`(subject_id,artifact_sha256,snapshot_id)` 唯一约束、subject/snapshot 外键、索引与 Hibernate `validate` 均通过。

**V45–V51 状态**：已在隔离 MySQL 8.0.46 完成 **V1–V51 fresh** 与 **V49→V51 升级**；患者主索引、站内通知、审计 payload、特征/观察项版本列、批量随访表、独立观察项表与 `subject.sex` 的唯一约束、外键、索引及 Hibernate `validate` 均通过。

**V43/V44 状态**：已在隔离 MySQL 8.0.46 完成 **V1–V44 fresh** 与 **V42→V44 升级**；`validation_cohort_enrollment.workflow_status`、`validation_workflow_event` 的主键、外键、索引、CHECK 与 Hibernate `validate` 均通过。生产部署、真实进程中断演练仍待补做。

**V41 状态**：已在隔离 MySQL 8.0.46 完成 **V1–V41 fresh** 与 **V40→V41 升级**；`research_cohort_version` / `research_cohort_case` 的主键、外键、唯一约束、`validation_follow_up` 的失访列与 Hibernate `validate` 均通过。上线前仍需按生产参数复跑部署与备份恢复。

## V44 增量（2026-12-04）

- 隔离实例：MySQL **8.0.46**，独立临时 datadir，端口 13312；未连接现有 MySQL80 服务或业务库。
- Fresh：`adcr_v44_fresh` 启动当前 jar，Flyway 成功应用 **V1–V44**（44 migrations），`flyway_schema_history` 到 v44、全部 success，Hibernate `validate` 通过并记录 `Started BackendApplication`。
- Upgrade：`adcr_v44_upgrade` 先以 `SPRING_FLYWAY_TARGET=42`、`SPRING_JPA_HIBERNATE_DDL_AUTO=none` 到 V42；再正常启动，仅应用 **V43/V44** 两个迁移，v44 `validate` 通过并启动成功。
- Schema 核对：`validation_workflow_event(id,enrollment_id,from_status,to_status,action,actor_id,comment,next_role,created_at)` 主键、enrollment/actor 外键、状态 CHECK、enrollment/next_role 索引均存在；`validation_cohort_enrollment.workflow_status` 存在。
- 范围限制：V44 的 fresh/upgrade 已验收；V44 之后的备份恢复、生产部署与真实进程中断演练仍未执行。

## V42 增量（2026-12-03）

- 隔离实例：MySQL **8.0.46**，独立临时 datadir，端口 13312；未连接现有 MySQL80 服务或业务库。
- Fresh：`adcr_v42_fresh` 启动当前 jar，Flyway 成功应用 **V1–V42**（42 migrations），`flyway_schema_history` 到 v42、全部 success，Hibernate `validate` 通过并记录 `Started BackendApplication`。
- Upgrade：`adcr_v42_upgrade` 先以 `SPRING_FLYWAY_TARGET=41`、`SPRING_JPA_HIBERNATE_DDL_AUTO=none` 到 V41；再正常启动，仅应用 **V42**，v42 `validate` 通过并启动成功。
- Schema 核对：`validation_case_prediction` 的 `id` 自增主键、`(subject_id,artifact_sha256,snapshot_id)` 唯一键 `uq_validation_prediction_source`、subject/snapshot 外键、`(subject_id,artifact_sha256,created_at)` 索引均存在；`risk` 为 `decimal(6,5)`，`input_sha256`/`artifact_sha256` 为 `char(64)`，`created_at` 为 `timestamp(6)`。
- 范围限制：V42 的 fresh/upgrade 已验收；V42 之后的备份恢复、生产部署与真实进程中断演练仍未执行。

## V41 增量（2026-12-03）

- 隔离实例：MySQL **8.0.46**，独立临时 datadir，端口 13311；未连接现有 MySQL80 服务或业务库。
- Fresh：`adcr_v41_fresh` 启动当前 jar，Flyway 成功应用 **V1–V41**，`flyway_schema_history` 到 v41、全部 success，Hibernate `validate` 通过并记录 `Started BackendApplication`。
- Upgrade：`adcr_v41_upgrade` 先以 `SPRING_FLYWAY_TARGET=39`、`SPRING_JPA_HIBERNATE_DDL_AUTO=none` 到 V39；再正常启动，应用 **V40/V41**，v41 `validate` 通过并启动成功。
- Schema 核对：`research_cohort_version` 的 `id` 主键、`(project_code,version_no)` 唯一约束、项目/用户外键与状态 CHECK；`research_cohort_case` 的复合主键、`(cohort_version_id,case_code)` 唯一约束、版本/受试者外键；`validation_follow_up.loss_reason/last_confirmed_date` 均存在。
- 范围限制：V41 的 fresh/upgrade 已验收；V41 之后的备份恢复、生产部署与真实进程中断演练仍未执行。

**V40 状态**：已在隔离 MySQL 8.0.46 完成 **V1–V40 fresh** 与 **V39→V40 升级**；`validation_grant_batch` 主键、`(created_by,idempotency_key)` 唯一约束、项目/创建人外键和 Hibernate `validate` 均通过。上线前仍需按生产参数复跑部署与备份恢复。

## V40 增量（2026-12-03）

- 隔离实例：MySQL **8.0.46**，独立临时 datadir，端口 13310；未连接现有 MySQL80 服务或业务库。
- Fresh：`adcr_v40_fresh` 启动当前 jar，Flyway 成功应用 **V1–V40**，`flyway_schema_history` 到 v40、全部 success，Hibernate `validate` 通过并记录 `Started BackendApplication`。
- Upgrade：`adcr_v40_upgrade` 先以 `SPRING_FLYWAY_TARGET=39`、`SPRING_JPA_HIBERNATE_DDL_AUTO=none` 到 V39；再正常启动，仅应用 **V40**，v40 `validate` 通过并启动成功。
- Schema 核对：`validation_grant_batch` 的 `id` 主键、唯一键 `(created_by,idempotency_key)`、项目/创建人外键以及项目+时间索引均存在；Flyway 成功记录 40 条迁移。
- 范围限制：V40 的 fresh/upgrade 已验收；V40 之后的备份恢复、生产部署与真实进程中断演练仍未执行。

**V39 状态**：已在隔离 MySQL 8.0.46 完成 **V1–V39 fresh** 与 **V38→V39 升级**；`patient_conclusion_template`、`patient_research_publication.template_code`、模板种子与 Hibernate `validate` 均通过。上线前仍需按生产参数复跑部署与备份恢复。

## V39 增量（2026-12-03）

- 隔离实例：MySQL **8.0.46**，独立临时 datadir，端口 13309；未连接现有 MySQL80 服务或业务库。
- Fresh：`adcr_v39_fresh` 启动当前 jar，Flyway 成功应用 **V1–V39**，`flyway_schema_history` 到 v39、全部 success，Hibernate `validate` 通过并记录 `Started BackendApplication`。
- Upgrade：`adcr_v39_upgrade` 先以 `SPRING_FLYWAY_TARGET=38`、`SPRING_JPA_HIBERNATE_DDL_AUTO=none` 到 V38；再正常启动，仅应用 **V39**，v39 `validate` 通过并启动成功。
- Schema 核对：`patient_conclusion_template(code,name,content,sort_order,active,created_at,updated_at)` 与 4 个标准模板种子存在；`patient_research_publication.template_code varchar(50) NULL` 存在。
- 范围限制：V39 的 fresh/upgrade 已验收；V39 之后的备份恢复、生产部署与真实进程中断演练仍未执行。

**V38 状态**：已在隔离 MySQL 8.0.46 完成 **V1–V38 fresh** 与 **V37→V38 升级**；V38 的 `research_project`/`research_project_member`、旧 enrollment 回填、新增列/约束与 Hibernate `validate` 均通过。上线前仍需按生产参数复跑部署与备份恢复。

## V38 增量（2026-12-03）

- 隔离实例：MySQL **8.0.46**，独立临时 datadir，端口 13308；未连接现有 MySQL80 服务或业务库。
- Fresh：`adcr_v38_fresh` 启动当前 jar，Flyway 成功应用 **V1–V38**，`flyway_schema_history` 到 v38、全部 success，Hibernate `validate` 通过并记录 `Started BackendApplication`。
- Upgrade：`adcr_v38_upgrade` 先以 `SPRING_FLYWAY_TARGET=37`、`SPRING_JPA_HIBERNATE_DDL_AUTO=none` 到 V37；插入旧 subject/enrollment 后正常启动，仅应用 **V38**，v38 `validate` 通过并启动成功。
- 回填核对：旧 enrollment 的 `project_code` 生成 `LEGACY-V38`、`status=REVIEW_REQUIRED` 项目；原 researcher 生成 active `RESEARCHER` 成员；原 enrollment 保持 `review_status=REVIEW_REQUIRED`，`consent_record_id` 为空，未自动转 APPROVED。
- Schema 核对：`research_project`、`research_project_member` 及其 CHECK/FK/主键存在；`validation_cohort_enrollment` 存在 `review_status/reviewed_by/reviewed_at/review_note/consent_record_id` 与 `idx_validation_enrollment_review`。
- 范围限制：V38 的 fresh/upgrade 已验收；V38 之后的备份恢复、生产部署与真实进程中断演练仍未执行。

## 近期增量（2026-11-20）

V29 在新的隔离 MySQL 8.0.46 从 V22 经 V27 升级，连续应用 V28 和 V29。旧人工预约原样保留。实际浏览器经已训练 Python 模型完成一次构造资料流程。Java 正常重启后，复读了跨版本预约回执、责任医生绑定、完成评估和医生说明的发布与撤回记录。现有数据库切换与正式部署独立处理。

独立 MySQL 8.0.46 容器已完成 V22→V27→V28。Flyway 历史完整，V27/V28 Hibernate 校验通过，升级前的人工中文预约原样保留。医生与患者通过 Edge 验证改期，Java 正常重启后按预约版本读回旧改期申请和新确认回执。现用入口仍使用原 V27 与 H2，本次隔离验收结束后已清理容器。

## 0. 历史执行结果（2026-11-18）

- 隔离实例：MySQL **8.0.46**，临时 datadir，回环端口 13306；未连接现有 MySQL80 服务或业务库。
- Fresh：`adcr_v22_fresh` 启动当前 jar，Flyway 成功应用 **V1–V22**，`flyway_schema_history` 全部 success，schema 版本 **v22**，Hibernate `validate` 通过，应用日志出现 `Started BackendApplication`。
- Upgrade：`adcr_v22_upgrade` 先以 `SPRING_FLYWAY_TARGET=12`、`SPRING_JPA_HIBERNATE_DDL_AUTO=none`、`RESEARCH_TASK_RECOVERY_ENABLED=false` 应用到 **V1–V12**；再以当前 jar 正常启动，应用 **V13–V22（10 个迁移）**，schema 到 **v22**，Hibernate `validate` 通过，应用成功启动。
- Schema 核对：`research_table_task.executor_id varchar(80) NULL`、`lease_expires_at datetime NULL`；`visit.version_no`、`is_current`、`replaces_id`；`model_release` 表均存在，`flyway_schema_history` 全部 success。
- 备份恢复：`mysqldump` 备份后 DROP/重建库并导入，subject、COMPLETED research task、`model_release` 均回读一致，应用接口与 Hibernate `validate` 通过。步骤和证据见 [MySQL 备份恢复与任务耐久性演练](MySQL_Backup_Restore_Drill.md)。
- 租约恢复：插入过期无主 RUNNING 任务与另一实例有效租约任务，重启后过期任务置 `OUTCOME_UNKNOWN`/`RESEARCH_EXECUTION_INTERRUPTED`，有效租约保持 RUNNING。该演练使用“停止实例留下的过期行”模拟，不是真实评估中途杀进程。
- **V22 修复记录**：首次 fresh 在真实 MySQL 报 `Cannot drop index 'uq_visit_subject_code': needed in a foreign key constraint`（1553）。V22 已改为先建 `idx_visit_subject_current(subject_id,is_current)` 再删旧唯一约束；H2 不暴露该索引依赖，因此必须保留真实 MySQL 验收。
- **范围限制**：V1–V22 已在隔离 MySQL 8 执行；生产部署、生产备份策略、在线恢复和真实进程中断演练仍未执行。

## 1. 核对实例，准备隔离库

用 MySQL 客户端的本地登录配置连接专用实例。三个库名均用于本次验收，`CREATE DATABASE` 不加 `IF NOT EXISTS`；若名字已存在就停止并另取名字，不覆盖已有库。使用 MySQL 8 服务器，记录 `SELECT VERSION()` 输出；MySQL 5.7 不代替本项验收。

```sql
SELECT VERSION();
CREATE DATABASE adcr_v22_fresh CHARACTER SET utf8mb4;
CREATE DATABASE adcr_v22_upgrade CHARACTER SET utf8mb4;
CREATE DATABASE adcr_v22_restore CHARACTER SET utf8mb4;
```

仅为这三个库分配测试账号所需权限。按 [后端 README](../backend/README.md#启动) 设置数据库账号、口令和 JDBC 地址。每次启动使用回环地址和临时端口（`SERVER_ADDRESS=127.0.0.1`、`SERVER_PORT=0`），记录 Java 日志里实际端口。历史规则任务的种子由对应旧版本生成，新评估使用独立的表格研究宿主。

## 2. 全新迁移与 V12 升级

从仓库 `backend/` 目录运行，以下示例用 PowerShell。先对 fresh 库启动一次正常版本；等 Flyway 完成 V1–V22 和 Hibernate 验证，记录日志后正常关闭。

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SERVER_PORT = '0'
# 使用专用实例端口替换 13306；账号与口令按后端 README 设置。
$env:ADCR_DB_URL = 'jdbc:mysql://127.0.0.1:13306/adcr_v22_fresh?connectionTimeZone=UTC'
.\mvnw.cmd -B -ntp spring-boot:run
```

把地址切到 `adcr_v22_upgrade`，在隔离检出的 V12 版本启动应用。用公开 fixtures 保存至少一个旧规则任务和一个已完成的结果，记下任务 ID、幂等键及回读内容，再正常关闭 Java。通过以下查询确认已迁移到 V12 且 V13 未应用。新版本仅回读这些历史规则任务。

```sql
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT COUNT(*) AS research_tables FROM information_schema.tables
 WHERE table_schema = DATABASE() AND table_name IN ('research_table_snapshot', 'research_table_task');
```

备份并恢复到 `adcr_v22_restore`。以下命令使用 MySQL 8 客户端；`adcr-test` 指向上一步核对过的专用实例，备份文件用新路径。使用 `--result-file` 避免 PowerShell 输出重编码。

```powershell
mysqldump --login-path=adcr-test --single-transaction --no-tablespaces --set-gtid-purged=OFF --result-file=adcr-v12.sql adcr_v22_upgrade
if ($LASTEXITCODE -ne 0) { throw 'MySQL backup failed' }
mysql --login-path=adcr-test adcr_v22_restore --execute="source adcr-v12.sql"
if ($LASTEXITCODE -ne 0) { throw 'MySQL restore failed' }
Remove-Item Env:SPRING_FLYWAY_TARGET
```

分别对原升级库和恢复库正常启动应用，检查 V13–V22 只应用一次、研究表齐全，既有研究序列、任务回读、结果版本、授权和幂等行为与 V12 时一致。正常关闭再重启后重复只读核对。迁移或恢复失败保留首个错误及日志；不编辑历史迁移脚本或清理现有表规避失败。

## 3. 研究任务耐久性与租约恢复

本次使用同一批公开构造样例和独立宿主清单，在专用库准备研究快照，并完成以下回读：

- 恢复后保存的 COMPLETED 研究任务可用原 ID 回读，结果和版本不变；subject 与 `model_release` 记录同样回读。
- 模拟已停止实例留下的过期 RUNNING 任务：重启后回收为 `OUTCOME_UNKNOWN`、`error_code=RESEARCH_EXECUTION_INTERRUPTED`，执行者/租约/执行 ID 清空；另一实例仍持有有效租约的任务保持 RUNNING。
- 手工构造过期租约必须使用 `UTC_TIMESTAMP()`；应用 JDBC 连接使用 `connectionTimeZone=UTC`，用本地 `NOW()` 会得到未来时间而无法触发回收。

真实评估请求执行中途杀进程、生产进程守护、在线恢复和备份加密仍未执行；不得把本次“过期行模拟”写成真实中断演练。完整命令、回读结果和边界见 [MySQL 备份恢复与任务耐久性演练](MySQL_Backup_Restore_Drill.md)。

留存 MySQL 版本、两次迁移清单、备份恢复回执、重启前后响应和 Python 计数。H2、MySQL 5.7 及尚未执行的项目分别记录。
