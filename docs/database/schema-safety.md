# PostgreSQL Schema Safety Preparation

## Status and scope

This directory contains a reviewed migration preparation package for the task
execution and adaptive preparation-time estimation entities. It is not an
automatic migration mechanism. The application currently uses Hibernate
`ddl-auto=update`, and the production schema has not been inspected in this
phase. Do not execute the SQL until the deployed schema has been captured and
reconciled with this document.

The preparation is intentionally additive. It does not alter existing order,
order-item, or food-item columns. It adds the two persistence tables required
by the scheduling implementation and supporting indexes. The three task and
adaptive feature flags remain disabled until the baseline is verified.

## Entity-to-schema contract

The contract below is derived from the current JPA mappings:

| Entity | Physical table | Required keys and constraints |
| --- | --- | --- |
| `KitchenTaskExecution` | `public.kitchen_task_executions` | Identity `bigint` primary key; non-null `order_item_id` and `food_item_id` foreign keys; unique `(order_item_id, schedule_generation)`; non-null `resource`, `quantity`, `schedule_generation`, `predicted_duration_seconds`, `status`, `dispatched_at`, `updated_at`, and `version`; timestamp fields nullable unless stated; non-negative execution check. |
| `FoodItemResourceEstimate` | `public.food_item_resource_estimates` | Identity `bigint` primary key; non-null `food_item_id` foreign key; unique `(food_item_id, resource)`; non-null `resource`, `preparation_estimate_seconds`, `updated_at`, and `version`; non-negative estimate check. |

The parent tables must exist before these tables can be created:

- `public.order_items(id)` is referenced by `kitchen_task_executions.order_item_id`.
- `public.food_item(id)` is referenced by both adaptive tables. `FoodItem` has
  no explicit `@Table` name, so the current Spring/Hibernate physical naming
  convention is expected to produce the singular `food_item` name. Confirm the
  deployed name with the queries below; do not assume it.

`KitchenResourceType` and `TaskExecutionStatus` are stored as strings because
the entities use `@Enumerated(EnumType.STRING)`. The entity mappings do not
declare database enum types or enum check constraints, so this preparation does
not add them. `LocalDateTime` values are represented as `timestamp(6) without
time zone`; the application binds them in UTC.

The unique constraints provide the lookup indexes for the latest execution and
the locked food-item/resource estimate. The additional
`idx_task_execution_item_status` supports open-execution lookups. The
`order_items(order_id)` index supports the join used when abandoning open task
executions during order status changes. Verify whether an equivalent existing
index already covers that leading column before retaining the prepared index.

No new column is required on `orders`, `order_items`, or `food_item` by these
two entities. The existing parent primary keys, compatible data types, and
referential integrity are prerequisites.

## Read-only production inspection

Run these queries with a read-only PostgreSQL role against the deployed
database. They do not modify schema or data. Capture the output with the
deployment evidence and redact connection details, credentials, and sensitive
business data.

### Server and schema identity

```sql
SELECT current_database(), current_user, current_schema(), version();

SELECT nspname AS schema_name
FROM pg_namespace
WHERE nspname NOT LIKE 'pg_%'
ORDER BY nspname;
```

### Relevant tables and columns

```sql
SELECT table_schema, table_name
FROM information_schema.tables
WHERE table_schema = 'public'
  AND table_name IN (
      'orders',
      'order_items',
      'food_item',
      'food_items',
      'kitchen_task_executions',
      'food_item_resource_estimates'
  )
ORDER BY table_name;

SELECT table_schema,
       table_name,
       ordinal_position,
       column_name,
       data_type,
       udt_name,
       is_nullable,
       column_default
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name IN (
      'orders',
      'order_items',
      'food_item',
      'food_items',
      'kitchen_task_executions',
      'food_item_resource_estimates'
  )
ORDER BY table_name, ordinal_position;
```

If `food_items` exists but `food_item` does not, stop and reconcile the
physical naming strategy before preparing foreign keys. Do not point the SQL
at a guessed table name.

### Keys, checks, and foreign keys

```sql
SELECT ns.nspname AS schema_name,
       rel.relname AS table_name,
       con.conname AS constraint_name,
       con.contype AS constraint_type,
       pg_get_constraintdef(con.oid, true) AS definition
FROM pg_constraint con
JOIN pg_class rel ON rel.oid = con.conrelid
JOIN pg_namespace ns ON ns.oid = rel.relnamespace
WHERE ns.nspname = 'public'
  AND rel.relname IN (
      'order_items',
      'food_item',
      'kitchen_task_executions',
      'food_item_resource_estimates'
  )
ORDER BY rel.relname, con.conname;
```

### Index coverage

```sql
SELECT schemaname, tablename, indexname, indexdef
FROM pg_indexes
WHERE schemaname = 'public'
  AND tablename IN (
      'order_items',
      'kitchen_task_executions',
      'food_item_resource_estimates'
  )
ORDER BY tablename, indexname;
```

### Data-quality preflight if either target table already exists

These checks are read-only and are required before choosing an `ALTER` or
backfill path for a table created by `ddl-auto=update` or an earlier manual
change. Replace no identifiers; run them only when the corresponding table is
present.

```sql
SELECT order_item_id, schedule_generation, COUNT(*) AS duplicate_count
FROM public.kitchen_task_executions
GROUP BY order_item_id, schedule_generation
HAVING COUNT(*) > 1;

SELECT food_item_id, resource, COUNT(*) AS duplicate_count
FROM public.food_item_resource_estimates
GROUP BY food_item_id, resource
HAVING COUNT(*) > 1;

SELECT COUNT(*) AS orphan_task_order_items
FROM public.kitchen_task_executions execution
LEFT JOIN public.order_items item ON item.id = execution.order_item_id
WHERE item.id IS NULL;

SELECT COUNT(*) AS orphan_task_food_items
FROM public.kitchen_task_executions execution
LEFT JOIN public.food_item item ON item.id = execution.food_item_id
WHERE item.id IS NULL;

SELECT COUNT(*) AS orphan_estimate_food_items
FROM public.food_item_resource_estimates estimate
LEFT JOIN public.food_item item ON item.id = estimate.food_item_id
WHERE item.id IS NULL;

SELECT COUNT(*) AS invalid_task_values
FROM public.kitchen_task_executions
WHERE quantity <= 0
   OR schedule_generation <= 0
   OR predicted_duration_seconds < 0
   OR (actual_duration_seconds IS NOT NULL
       AND actual_duration_seconds < 0);

SELECT COUNT(*) AS invalid_estimate_values
FROM public.food_item_resource_estimates
WHERE preparation_estimate_seconds < 0;
```

## Safe baseline and migration procedure

1. Confirm F2B is committed and the repository is clean. This package does not
   change application configuration or enable any feature flag.
2. Use a read-only role to capture the inspection output above. Confirm the
   actual schema, parent primary keys, column types, constraints, and equivalent
   indexes. Compare the result with the JPA entity contract; do not treat local
   Hibernate output as proof of production compatibility.
3. Capture a production schema-only baseline and a restorable data backup using
   the platform-approved Render PostgreSQL procedure. A typical PostgreSQL
   schema baseline is `pg_dump --schema-only --no-owner --no-privileges`.
   Record database engine/version, timestamp, application release, and backup
   verification. Do not place connection strings or backup credentials in this
   repository.
4. If either target table exists, stop the prepared V1 script. Reconcile it
   manually: resolve column/type/nullability drift, duplicate keys, orphan
   rows, and missing constraints with a reviewed forward migration. Do not
   drop or rename an existing production table to make the script pass.
5. If both target tables are absent and parent tables match, review
   `V1__task_execution_adaptive_estimation_baseline.sql` against the captured
   baseline. Run it in a controlled maintenance window with transaction error
   stopping enabled. The script fails before creating anything when the parent
   table contract is not present or either target table already exists.
6. Re-run the read-only table, constraint, index, and data-quality queries.
   Confirm that the application database role can use the new tables and that
   the identity sequences, foreign keys, unique keys, checks, and indexes are
   present. Validate with the same release while all task execution and adaptive
   flags remain disabled.
7. Only after the production baseline and migration have been validated should
   the application configuration move from `spring.jpa.hibernate.ddl-auto=update`
   to `validate` in a separately reviewed release. First validate in a
   non-production environment against a schema produced by the reviewed SQL,
   then deploy the `validate` release. Hibernate must not be allowed to create
   or alter production objects during this transition.
8. Activate task execution, adaptive scheduling, and adaptive estimation only
   through the existing staged feature-flag process after schema validation and
   application smoke checks. This document does not authorize activation.

The current configuration remains `ddl-auto=update` at
`src/main/resources/application.properties:8` because the deployed baseline is
not established by this repository-only phase. Changing it before inspection
could prevent startup on a drifted schema or, worse, hide an incomplete
baseline.

## Backup, rollback, and recovery

- Before any production DDL, retain a tested backup/snapshot and a schema-only
  dump. Confirm that restoration credentials and the recovery owner are
  available. A backup that has not been restore-tested is not sufficient
  evidence of rollback readiness.
- If the prepared SQL fails inside its transaction, keep the transaction
  rolled back and investigate the reported baseline mismatch. Do not bypass
  the guards or remove constraints to force startup.
- If the transaction commits but the application has not written task or
  estimate data, a reviewed rollback may remove only the newly created tables
  and indexes after confirming no dependent objects exist. This is an
  exceptional operation and is intentionally not embedded in the SQL file.
- After application writes or feature activation, prefer restoring the approved
  backup into a controlled recovery target or applying a forward corrective
  migration. Do not drop populated production tables as an ad hoc rollback.
- If `ddl-auto=validate` prevents startup, keep the flags disabled, compare the
  validation error with the captured baseline, and fix the schema forward or
  restore the previous application release. Do not revert to `update` as a
  production workaround without a new review.

## Deployment prerequisites still outstanding

- Production read-only schema inspection and a schema-only baseline.
- Confirmation that the parent table is `public.food_item` rather than an
  alternate physical name.
- Backup and restore verification under the Render PostgreSQL process.
- Review and, if necessary, adjustment of the SQL against the actual production
  schema and PostgreSQL version.
- Controlled execution and post-migration validation.
- A separate release changing `ddl-auto` to `validate` after the baseline is
  proven.
- Only then: staged activation of the disabled scheduling and adaptive
  estimation flags.
